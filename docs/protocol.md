# 离线白板同步协议 v1

这份约定供 Android 画布、Room 同步层和 Spring Boot 服务共同使用。各端可用 [JSON 样本](fixtures/) 联调。本文描述目标协议，开发用 WebSocket 回显只供检查连通性。

## 一笔怎样表示

- `roomId` 是 HTTP 建房或查房接口返回的房间标识。同步消息里统一写作字符串。用户输入的房间码只用于查房。
- `deviceId` 是安装时生成并持久化的小写 UUID。每次抬笔分配一个新的小写 UUID 作为 `strokeId`。一次擦除可以引用多个已有笔迹编号。离线补发沿用保存的编号。
- `points` 是按采样顺序排列的 `[x, y]` 整数对，两轴范围均为 0 至 1000，端点有效。原点在白板左上角，x 向右、y 向下。Android 根据实际画布区域将坐标映射到逻辑画布，取最近整数，再限制在边界内。一点表示点画，抬笔后才提交整笔。
- `colorArgb` 是 Android ARGB 的有符号 32 位整数，例如红色 `0xFFD32F2F` 写作 `-2937041`。`width` 是正的有限数，以逻辑画布单位计，两端按 Java `float` 解释。显示时按画布缩放。点序、样式、作者和绘制计数都是不可变内容。
- `orderCounter` 是新增操作的逻辑计数，类型为有符号 64 位整数。空状态的上限为 0，操作从 1 起。每次本地产生操作，在同一个 Room 事务里读取设备已见上限，取它与房间已见上限的较大值加一，保存新计数、业务行和待发记录。设备上限跨房间持久化，接收远端快照或增量时也取较大值。达到 `Long.MAX_VALUE` 时分配失败，避免回绕。
- `opId` 标识一次操作，格式为「设备 UUID + 冒号 + 十进制计数」（无前导零）。新增和擦除各占用一次计数。断线重发沿用原 `opId` 和原内容。

从旧版 Android 升级时，原先以操作号充当笔迹编号的待发记录会在补发前落库转换为固定的 UUID。待发擦除中的对应目标也在同一事务中转换，原操作号和计数继续沿用。

## 连接和消息

建房用 `POST /api/rooms`，按房间码查房用 `GET /api/rooms/by-code/{code}`。进入白板后，客户端连 `/ws/board`。每条 WebSocket 文本消息都是一个 JSON 对象，含整数 `version: 1`、大写的 `type` 和 `roomId`。

1. **JOIN，手机发给服务。** 例如 `{"version":1,"type":"JOIN","roomId":"42","deviceId":"10000000-0000-4000-8000-000000000001"}`。服务将连接绑定到该房间。
2. **SNAPSHOT，服务发给刚加入的手机。** `state.strokes` 包含全部已知笔迹，`state.tombstones` 包含全部已擦编号，`state.maxSeenCounter` 包含写和擦的最大已见计数。空房间传两个空数组和 0。计数必须覆盖快照中所有笔迹的计数。
3. **UPDATE，手机提交，服务持久化后向房间转发。** 消息还含 `opId`、`deviceId`、`counter` 和 `delta`。当 `delta.kind` 为 `ADD`，`delta.stroke` 是完整笔迹，其中的作者和绘制计数必须等于外层设备和计数。当类型为 `ERASE`，`delta.strokeIds` 是一个或多个目标编号，重复编号只产生一个擦除标记。服务转发时保留原操作标识。
4. **ACK，服务发给提交者。** v1 固定为四个字段，`version` 是整数 `1`，`type` 是字符串 `"ACK"`，`roomId` 和 `opId` 原样取自收到的 UPDATE，均为字符串。见 [ACK 样本](fixtures/ack.json)。服务把业务数据、房间计数和去重记录放进同一事务，提交成功后才回 ACK。若原 ACK 丢失，同房间同 `opId` 的相同操作再次到达时重发 ACK。内容摘要由服务端内部用于去重，同一操作号指向不同内容时按协议错误处理。ACK 无 `payloadHash` 字段。客户端只按匹配的房间和操作号删除待发记录。

首次进入或重连时，服务按房间顺序先发完整快照，再发之后的增量。客户端将快照与本地状态合并并落库，期间缓冲后续增量，之后按原操作号补发待发队列。切房后，只接收当前房间、当前连接代次的消息。

## 画面怎样收敛

同一房间的笔迹按 `strokeId` 合并。编号和全部内容都相同算重放，同编号内容不同则整次合并失败。擦除集合取并集，房间计数取最大值。擦除不要求已经见过原笔，标记保留到房间结束。双方最终收到相同的有效操作后，按任何顺序或分批合并都得到相同状态。

绘制时从全部笔迹里排除已擦编号，依次按 **逻辑计数（数字）、设备 UUID（字符序）、笔迹 UUID（字符序）** 升序排列，后画的覆盖在上层。UUID 使用固定的小写格式，字符序与系统语言无关。用手机时间或数组到达顺序排笔都会使两台手机出现不同的覆盖效果。

## 完整房间状态的 SHA-256

手机和服务端把同一房间合并后的 `BoardState` 传给 `CanonicalCodec.sha256(state)`，返回 64 位小写十六进制字符串。需要定位差异时，`CanonicalCodec.encode(state)` 可取出摘要对应的 UTF-8 JSON 字节。运行状态、待发条数、设备本地计数和保存时间不参与计算。

v1 紧凑 JSON 无 BOM、缩进或末尾换行。根字段依次为 `version`、`roomId`、`strokes`、`tombstones`、`maxSeenCounter`。全部笔迹按笔迹 UUID 升序写入，包含已擦笔迹。每笔依次写 `strokeId`、`deviceId`、`orderCounter`、`colorArgb`、`width`、`points`，保留点的采样顺序。擦除标记按 UUID 升序写入，包含原笔尚未送达的编号。画布显示时仍按绘制层级排序。

计数、颜色和坐标均为十进制整数。笔宽先解释为 Java `float`，再按 `new BigDecimal((double) width).stripTrailingZeros().toString()` 写作 JSON 数字。例如 `4` 和 `4.0` 的规范形式都是 `4`，`0.1f` 的规范形式是 `0.100000001490116119384765625`。房间摘要只用于整板状态比对；单次 UPDATE 的保存回执仍按 `roomId` 和 `opId` 匹配。

每个用例从空房间开始，按 `frames` 顺序处理样本，再核对从底到顶的可见笔迹 ID 和完整摘要。两个空白画面也可能有不同摘要，例如其中一个已经保存了擦除标记。四组预期结果见[房间状态对照样本](fixtures/expected-board.json)。

## 队友怎样用样本核对

1. 李康将 [新增样本](fixtures/add-stroke.json) 的三个点连起来，应得到笔宽 6.5 的红线，经过逻辑坐标 (136, 192)。
2. 孙华为和张凌昊各自从空房间依次处理 [擦除样本](fixtures/erase-strokes.json)、同一条新增消息、重复的新增消息。应留下 1 条完整笔迹、2 个擦除标记、0 条可见笔迹，房间计数为 9。
3. 在上一步的本地状态上合并 [房间快照](fixtures/room-snapshot.json)。完整笔迹有 2 条，只显示编号结尾为 0102 的蓝线。之后再次收到红线或快照，结果相同。
4. 服务端提交 [新增样本](fixtures/add-stroke.json) 成功后回 [ACK 样本](fixtures/ack.json)。安卓收到匹配的 ACK 后确认该笔并移除对应待发记录。再次收到同一 ACK 时保持原状态。

共享模块的 `SyncMessageCodec.decode(text)` 返回消息类型和对应数据。收到 UPDATE 可把 `message.update` 交给 `MergeEngine.apply`，收到 SNAPSHOT 可读取 `message.snapshot`。服务端使用 `encodeSnapshot(state)` 发送快照，持久化成功后使用 `encodeAck(roomId, opId)` 生成回执。编解码失败以 `IllegalArgumentException` 报告。连接所属房间、设备身份和操作去重由通信层核对。

当前两端沿用 Android 已使用的容量值。按整帧 UTF-8 字节计，JOIN、UPDATE、ACK 上限为 64 KiB，SNAPSHOT 为 16 MiB。每条 ERASE 最多列出 100 个目标，每份快照分别允许 500 条笔迹和 500 个擦除标记。

## 联网房间对象与实时成员

对象操作通过 `POST /api/rooms/{pageId}/objects/exchange` 交换。请求携带上次确认的服务端游标与最多 16 条本机操作，响应携带新游标、是否还有数据以及最多 32 条操作。操作由页面、设备号和逻辑计数唯一标识，重发相同操作只确认一次。服务端按页面串行提交，客户端把收到的操作和游标一起保存到 Room。对象位置、尺寸、颜色和文字分别合并。

`/ws/presence?room={roomId}` 提供房间成员、位置、选区和未落笔的笔迹预览。成员流以根房间为单位，位置和预览附带页面 ID。连接结束或租约到期后移出成员列表，光标在短时间内得不到更新时隐藏。临时预览独立于笔迹确认流程。

更新服务端时运行 Flyway V5，并让反向代理对 `/ws/presence` 保留 WebSocket Upgrade。连接旧服务端时仍可同步 v1 笔迹，新增对象保存在设备上等待补发。
