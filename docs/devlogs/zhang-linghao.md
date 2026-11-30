# 张凌昊 · 数据层与同步开发日志

## 2026-11-30 · 张21/23/24/25 取证文档

先合并了 main 的 8 个提交（含孙华为两台模拟器的联调记录与 T06/T07/T10 服务端证据）。

| 步骤 | 文档 | 内容 |
|---|---|---|
| 张21 | `docs/tests/touch-network.md` | T09 书写中断网：步骤、记录表、通过标准、证据位置 |
| 张23 | `docs/tests/force-stop.md` | T05 离线强停重开：adb 命令、重开核对项、自动化先验 |
| 张24 | `docs/tests/network-performance.md` | N01 在线 20 笔延迟、N03 重连耗时，统一时基口径与空表 |
| 张25 | `docs/tests/device-evidence.md` | 最终证据索引：版本基线、设备清单、T01–T10 证据位置 |

四份文档都写清了「怎么测、记什么、什么算过」，**实测数值一律标「待实测」，没有用估算值占位**——
双机复跑后按表填写即可，避免答辩时被追问数据来源。

已引用的自动化证据：78 项 JVM 单测、4 项 `RoomTransactionTest`、2 项 `RoomRecoveryTest`。

### 回归

```text
:android-app:assembleDebug                    BUILD SUCCESSFUL
:android-app:testDebugUnitTest                78 项 / 0 失败
:android-app:compileDebugAndroidTestJavaWithJavac  通过
```

## 2026-11-29 · 本机起服务端验证连通（张02 的前置）

本机没有 Docker，但有 MySQL80 服务；`dev-echo` profile 排除了 DataSource 与 Flyway，
所以不碰数据库也能起服务，用来验证手机端到服务端的连通性（张02）。

```bash
./gradlew :sync-server:bootJar
java -jar sync-server/build/libs/sync-server-0.1.0-SNAPSHOT.jar \
  --spring.profiles.active=dev-echo --server.address=127.0.0.1 --server.port=8080
```

实测：

```text
GET /healthz        → HTTP 200 {"status":"UP"}
WS  /ws/board       → 发 {"version":1,"type":"JOIN",...,"note":"中文回显检查"}
                      收到原样回显（中文正常）
```

> 注：.NET 的 `ClientWebSocket` 对 `Connection: upgrade, keep-alive` 头校验过严，
> 用 Node 内置 WebSocket 才能连上；这是客户端怪癖，与服务端无关。

**真实同步（快照/增量/ACK）需要 MySQL**：`application.yml` 默认连
`jdbc:mysql://127.0.0.1:3306/whiteboard`，用户名 `whiteboard`，密码由
`WHITEBOARD_DB_PASSWORD` 提供。本机 MySQL80 的 root 有密码，需要组内提供凭据后才能跑正式 profile。

## 2026-11-29 · 张20 会话隔离测试 + 张22 强停重开恢复测试

先合并了 main 上的 4 个提交（李康的房间入口与画笔设置），再补两块测试。

### 张20：同步层会话隔离与重试（SyncClientTest 增至 20 项）

| 用例 | 断言 |
|---|---|
| 切房 | `open(B)` 之后旧房间的 SNAPSHOT / UPDATE 回调全部丢弃，不写进新房间 |
| 重复网络回调 | `reconnectNow()` 在 CONNECTING / READY 阶段不重复建连 |
| 旧代次消息 | 重连产生新代次后，旧 listener 的消息被丢弃 |
| 缓冲顺序 | 快照前积压的两条 ADD 按到达顺序重放，绘制顺序正确 |

### 张22：强停重开恢复（`androidTest/.../data/RoomRecoveryTest.java`）

- 用**真实文件库**而不是内存库：写库 → `database.close()` → 重新打开同一文件。
- 断言：已确认笔迹、待发操作、**原 opId 与计数**、`device_meta.maxSeenCounter`、
  `room.initialized` 全部恢复（T05 的核心）。
- 另一条用例验证擦除墓碑恢复后旧笔不复活（T04 的持久化部分）。
- 需要真机/模拟器执行：

```bash
./gradlew :android-app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=cn.edu.btbu.whiteboard.data.RoomRecoveryTest
```

### 回归

```text
:android-app:assembleDebug                    BUILD SUCCESSFUL
:android-app:testDebugUnitTest                78 项 / 0 失败
:android-app:compileDebugAndroidTestJavaWithJavac  通过
```

## 2026-11-28 · 张18 网络监听 + 张19 退避重连与快照前缓冲

### 张18 `sync/NetworkMonitor.java`

- `registerDefaultNetworkCallback` 监听默认网络，并要求具备 `NET_CAPABILITY_INTERNET`
  （连了 Wi-Fi 但没网不触发重连风暴）。
- 网络恢复 → `SyncClient.reconnectNow()`（跳过退避立即重连）；丢网不主动操作，
  交给发送失败触发的退避。
- `stop()` 撤销回调；`WhiteboardApp.attachNetworkMonitoring(client)` 返回 detach Runnable，
  离房时调用。
- Manifest 增加 `ACCESS_NETWORK_STATE`（之前只有 INTERNET）。

### 张19 `SyncClient` 重连与缓冲

- `ReconnectPolicy`：指数退避 1s 起、30s 封顶、±20% 抖动，随机源可注入以便复现。
- 状态机新增 `RECONNECTING`：连接失败/超时不再停在 `FAILED`，而是按退避自动重连；
  用户 `close()` 后才停止。
- **快照超时**（默认 10s）：JOIN 后没等到可落库的快照 → 停会话重连。
- **ACK 超时**（默认 15s）：已发出但待发队列未清空 → 重连补发（原 opId 不变）。
- **快照前增量缓冲**：READY 之前的 UPDATE 进有界 FIFO（200 条 / 2 MiB），
  快照 APPLIED 后按到达顺序重放；溢出则停会话重拉快照，不静默丢消息（T12）。
- **旧会话隔离**：每次连接尝试都开新代次（epoch），旧回调全部丢弃。
- `Scheduler` / `ExecutorScheduler` 抽出定时能力，测试用「手动时钟」驱动，不必真等 30 秒。

### 回归

```text
:android-app:assembleDebug      BUILD SUCCESSFUL
:android-app:testDebugUnitTest  72 项 / 0 失败
  ReconnectPolicyTest  4   ← 新增：退避序列/抖动/可复现
  SyncClientTest      16   ← 新增：缓冲重放、缓冲溢出、快照超时、ACK 超时、立即重连
```

### 仍缺

- 张20：会话隔离与重试的完整测试（重连后旧回调不写新房间等）
- 页面侧接入 `SyncClient` + `attachNetworkMonitoring`（李17/李18/李21）
- 双机实测（T03/T05/T09）

## 2026-11-27 · 张17 待发队列补发 + 跟随新操作

同步链路补上最后一段：快照落库后，把 Outbox 真正发出去，并持续跟随本地新操作。

### 做法

- 快照 APPLIED（READY）后，在主线程订阅 `repository.observeOutbox(roomId)`：
  1. 订阅会立刻推送现有队列 → 按 **counter 升序**逐条补发；
  2. 之后本地每产生一条新操作，同一订阅再次推送 → 立即发出；
  3. 同一次会话内每个 `opId` 只发一次（`sentOpIds`）；重连开新会话时清空重发——
     服务端按 `opId` 幂等，重发安全（对应 T06）。
- 失败处理：编码失败只记录 `lastError` 并跳过该条，不打断会话；`transport.send` 抛异常
  则停会话并置 `ConnectionState.ERROR`（不假同步）。
- 退订：`close()` / `fail()` 在主线程 `removeObserver`，避免泄漏与旧代次回调。
- `WhiteboardApp` 新增 `createSyncClient()`：按 `serverBaseUrl` 生成
  `ws(s)://host:port/ws/board`，供李康在进房时调用。

### 回归

```text
:android-app:assembleDebug      BUILD SUCCESSFUL
:android-app:testDebugUnitTest  63 项 / 0 失败
  BoardRepositoryContractTest  13
  CanonicalUpdateHasherTest     2
  RoomBoardRepositoryTest      13
  ProtocolCodecTest            13
  RoomApiTest                   6
  SyncClientTest               11   ← 新增 4 项补发用例
  StrokeHitTestTest             5
```

### 仍缺

- 张18：网络状态监听与断线唤醒
- 张19：重连退避、超时、旧会话清理
- 张20：SyncClient 完整重试/会话隔离测试
- 页面侧接入 `SyncClient`（李17/李18/李21）

## 2026-11-25 · 清理分支 + 张13 房间接口 + 张14 应用装配

### 清理

- 删除根目录的 `1111`（李康误提交的占位文件，内容只有一行名字）。
- `.run/Whiteboard.run.xml` 恢复原样（之前 Run 配置改名留下的暫存残留）。

### 张13 `sync/RoomApi.java`

- 建房 `POST /api/rooms`、按码查房 `GET /api/rooms/by-code/{code}`，字段与孙华为的 `RoomController` 对齐（`roomId` / `roomCode`，错误 `{code,message}`）。
- 房间码先在本地校验（6 位、不含 `I/O/0/1`，与服务端 `RoomService` 正则一致），不合法不发请求。
- 非 JSON 错误体退化成 `HTTP_<状态码>`；网络失败为 `NETWORK_ERROR`。
- 结果统一回到构造时传入的执行器（Android 传主线程）。

### 张14 `WhiteboardApp.java`

- 全 App 单例：`OkHttpClient`、`BoardDatabase`、`RoomBoardRepository`、`RoomApi`，页面用 `WhiteboardApp.from(context)` 取。
- 默认服务地址 `http://10.0.2.2:8080`（模拟器访问宿主机），真机用 `setServerBaseUrl()` 注入局域网 IP。
- **需要李康在 Manifest 登记**：`android:name=".WhiteboardApp"`，否则 `from()` 会抛明确异常。

### 附带

- ~~`sync/CrdtPayloadHasher.java`~~：原先我写了一个规范摘要适配器；韩云倩随后在 `data/CanonicalUpdateHasher` 提供了等价实现，已删掉我的重复版本，`WhiteboardApp` 改用她的。
- `android-app/build.gradle` 补 `implementation 'com.squareup.okhttp3:okhttp:3.14.9'`（张13/张16 的主源码都要用）。
- 对齐韩云倩的修订：`AckMessage` 只有 `roomId` + `opId`，`ProtocolCodec.decodeAck` 已跟随。

### 回归

```text
:android-app:assembleDebug   BUILD SUCCESSFUL
:android-app:testDebugUnitTest
  BoardRepositoryContractTest  13
  RoomBoardRepositoryTest      13
  ProtocolCodecTest            13
  RoomApiTest                   6
  SyncClientTest                7
  合计 52 项，0 失败
```

### 仍缺

- Manifest 登记 `WhiteboardApp`（李16）
- 页面接 Repository / RoomApi（李17、李18、李21）
- 张17：待发队列主动发送与 ACK 匹配

## 2026-11-25 · 张16 同步客户端 + 临时协议编解码

韩14 的 `SyncMessageCodec` 还没合入，为不阻塞联调，先按 `docs/protocol.md` 和 `docs/fixtures/` 写了一套临时编解码，链路跑通后只替换依赖即可。

### 新增文件

| 文件 | 作用 |
|---|---|
| `sync/ProtocolCodec.java` | JOIN/SNAPSHOT/UPDATE/ACK/REJECT/ERROR 的 JSON 编解码与校验（**临时实现**，正式版换韩14） |
| `sync/ProtocolException.java` | 非法报文异常，由客户端丢弃单条消息 |
| `sync/SyncTransport.java` | 传输抽象（连上/发送/断开），便于纯 JVM 测试注入假通道 |
| `sync/OkHttpSyncTransport.java` | OkHttp WebSocket 实现（正式通道） |
| `sync/SyncClient.java` | 张16：建连接 → 发 JOIN → 收并校验 SNAPSHOT → 交仓库落库 → 转 READY |

### 协议对齐点（按冻结文档）

- ACK **只解析 `roomId` + `opId`**（`payloadHash` 允许缺省，存在才交给仓库比对）
- `strokeId`/`deviceId` 校验为固定小写 UUID；`opId` 校验为 `UUID:计数`
- `points` 按协议取 0–1000 整数，编码时四舍五入并夹边界
- ADD 的内层 `deviceId`/`orderCounter` 必须等于外层
- SNAPSHOT 校验体积上限，且 `maxSeenCounter` 必须覆盖快照内所有笔迹计数
- 快照/增量/ACK 落库失败→停会话并把连接态置 `ERROR`，不假同步

### 回归

JVM 测试 **46 项全绿**（数据层 23 + 协议 12 + 会话 11）：

```text
JUnit version 4.13.2
..............................................
OK (46 tests)
```

### 联调前必须补的一行依赖

`android-app/build.gradle` 目前只在 `androidTestImplementation` 里有 OkHttp，
`OkHttpSyncTransport` 在主源码里，需要改成/补上：

```groovy
implementation 'com.squareup.okhttp3:okhttp:3.14.9'
```

否则 `:android-app:compileDebugJavaWithJavac` 会找不到 `okhttp3.*`。

### 未覆盖（后续步骤）

- 张17：待发队列逐条发送、远端 UPDATE 应用与 ACK 匹配的完整链路
- 张19：退避重连、超时、旧会话清理
- 张20：SyncClient 的完整重试/会话隔离测试（本轮的假通道测试是它的基础）

## 2026-11-25 · 联调阻塞修复：strokeId 独立编号 + ACK 字段对齐协议

孙华为在 `017855d` 上用安卓存进待发队列的一笔做联调，报了两处与冻结协议 `docs/protocol.md` 不一致的问题；已修并回归。

### 问题一：strokeId 被当成 opId 用

- **现象**：安卓提交的笔迹 `strokeId == opId`（形如 `设备UUID:7`），服务端 crdt-core 的 `BoardIds.uuid()` 只认严格小写 UUID，直接抛 `IllegalArgumentException("strokeId must be a lowercase UUID")`，**整条 UPDATE 被拒**。
- **协议要求**：`opId` 标识一次操作（`deviceId:counter`）；`strokeId` 是**每一笔独立的随机 UUID**（见 `docs/fixtures/add-stroke.json`）。
- **修复**：`RoomBoardRepository` / `InMemoryBoardRepository` 提交时生成独立 `UUID.randomUUID()` 作为 `strokeId`；`opId` 不变。重发时 payload 里带着原 `strokeId`，天然沿用。
- **连带修正**：擦除目标必须是 `strokeId`（不是 `opId`），测试里的擦除用例同步改正。

### 问题二：ACK 多要求了 payloadHash

- **现象**：安卓 `AckMessage` 强制要求 `payloadHash`，缺了就抛异常；`handleAck` 还比对 hash，不一致返回 `HASH_MISMATCH` 且不删待发。服务端按协议发的 ACK 只有 `roomId + opId`，于是**服务端已存好、手机却一直留在待发队列**。
- **协议要求**：ACK 只带 `roomId + opId`，客户端只按这两项匹配删除待发。
- **修复**：`AckMessage.payloadHash` 改为可选（保留三参构造、新增两参构造）；`handleAck` 只按 `roomId + opId` 匹配，只有对端带回校验值时才比对。

### 回归

- 主源码、仪器测试源码 `javac` 全量编译通过。
- JVM 测试 25 项全绿（新增 2 项“无 payloadHash 的协议 ACK”用例）：

```text
JUnit version 4.13.2
.........................
OK (25 tests)
```

## 2026-11-23 · 张01 接口交付 + 张04–张11 本地库落地

### 本轮完成

| 步骤 | 文件 | 状态 |
|---|---|---|
| 张01 | `android-app/src/main/java/cn/edu/btbu/whiteboard/data/BoardRepository.java` | ✅ 完成，契约测试 12 项全绿 |
| 张04 | `data/db/RoomEntity.java` | ✅ |
| 张05 | `data/db/StrokeEntity.java` | ✅ |
| 张06 | `data/db/StrokeTombstoneEntity.java` | ✅ |
| 张07 | `data/db/OutboxEntity.java` | ✅ |
| 张08 | `data/db/DeviceMetaEntity.java` | ✅ |
| 张09 | `data/db/BoardDao.java` | ✅ |
| 张10 | `data/db/BoardDatabase.java` | ✅ |
| 张11 | `android-app/src/androidTest/java/cn/edu/btbu/whiteboard/data/RoomTransactionTest.java` | ✅ 编译通过，待真机执行 |
| 张12 | `android-app/src/main/java/cn/edu/btbu/whiteboard/data/RoomBoardRepository.java` | ✅ 完成，单元测试 11 项全绿 |
| 张02 | `android-app/src/androidTest/java/cn/edu/btbu/whiteboard/sync/EndpointSmokeTest.java` | ✅ 写好并编译通过，**未执行**（等孙06/孙07 与真机） |
| 张03 | `docs/tests/mobile-connectivity.md` | ⏸ 需张02 的真实返回才能填，不预填 |

### 张01 交付内容

接口四组能力对齐分工表：

1. **观察**：`observeRoom` / `observeBoard` / `observeOutbox` / `observeFailedDrafts`，全部 `LiveData`。
2. **提交**：`submitStroke` / `submitErase`，后台执行、主线程回调 `SubmitCallback`。
3. **合并远端**：`mergeRemoteUpdate` / `applySnapshot`，返回 `ApplyResult`（含 `STORAGE_FAILED` 供 T12 停会话）。
4. **处理确认**：`handleAck` / `handleReject`，分别返回 `AckResult` / `RejectResult`，重复消息幂等。

配套模型在 `data/model/`：`Stroke`、`StrokePoint`、`PendingStroke`、`BoardUpdate`、`AckMessage`、`RejectMessage`、`RoomSnapshot`、`BoardSnapshot`、`RoomUiState`、`SubmitResult`、`FailedDraft`、`ConnectionState`、`ApplyResult`、`AckResult`、`RejectResult`。

另交 `data/memory/InMemoryBoardRepository`：纯内存实现，供李康在画布上先跑通“抬笔→提交→画出来”，接口不变即可换成 Room 实现。

### 与旧文档的差异（需在答辩前统一口径）

1. 分工方案 §2.3 写的是 Kotlin + `suspend` + `Flow`；计划表要求 **Java 接口 + LiveData + 异步回调**（项目用 View/XML，不用 Compose），本实现按计划表落地。
2. 方案 §2.2 列 6 张表（含 `failed_draft`），计划表“五张表”未单列草稿。**保留了 `failed_draft`**：REJECT 后草稿必须能强停重开后仍在，内存存不住，而 `BoardRepository.observeFailedDrafts` 也依赖它。共 6 张表。
3. 内存实现的摘要用 `PreviewPayloadHasher` 占位，**不是** CanonicalCodec。当前冻结协议的 ACK 不带 `payloadHash`，摘要暂不参与确认；若协议改回“带校验值”，必须换成韩16 的实现，否则两端 hash 对不上。

### 张12 交付内容

`RoomBoardRepository` 把三条事务边界落在 SQLite：

1. **提交**：同事务“读 device_meta → 占号 counter → 生成 opId/strokeId → 写 outbox”，提交后才回调“已保存到本机”。
2. **ACK**：同事务“按 roomId + opId 定位待发 → 合入已确认 → 删 outbox”；查不到 pending 即 `DUPLICATE`，落库失败返回 `STORAGE_FAILED`（不谎报、不误删待发）。协议 ACK 不带 payloadHash，只有对端带回时才比对。
3. **REJECT**：同事务“搬进 failed_draft → 删 outbox”，内容原样保留。

另：SNAPSHOT 用 `replaceConfirmed`（删旧写新）原子替换确认态并置 `initialized`，Outbox 保留；远端 UPDATE 按并集幂等合并并推进 `maxSeenCounter`。可见画面由 `observeBoard` 派生（S\D + 待发 ADD，按 counter→deviceId→strokeId 排序）。

为便于纯 JVM 测试，事务边界抽成 `TransactionRunner`，DAO 用 `FakeBoardDao` 替身，`RoomBoardRepositoryTest` 11 项全绿。

### 验证方式（可复跑）

- 主源码 `javac` 全量编译通过（androidx room 2.6.1 / lifecycle 2.8.7 / sqlite + android-37 平台 jar）。
- 仪器测试源码编译通过（androidx.test core 1.5.0 / ext-junit 1.1.5 / monitor 1.6.1 / okhttp 3.14.9）。
- `BoardRepositoryContractTest` 12 项全绿：

```text
JUnit version 4.13.2
............
Time: 0.101
OK (12 tests)
```

- `RoomBoardRepositoryTest` 11 项全绿，两套合计：

```text
JUnit version 4.13.2
.......................
OK (23 tests)
```

> **JVM 单测注意**：实体映射用了 `org.json`，在纯 JVM 上会命中 `android.jar` 的 stub 抛 `Stub!`。
> 复跑单测时要把 `org.json:json:20240303` 放在 `android.jar` 之前的 classpath（Robolectric 或 Gradle 单测依赖里加一份即可），否则提交会静默变成“本机保存失败”。

覆盖：提交即入 Outbox 且立即可画、未初始化房间拒写、未开房拒写、ACK 幂等、hash 不符不确认、REJECT 进草稿且不进画布、150 个编号拆 2 条 ERASE 且立即隐藏、远端 UPDATE 去重、SNAPSHOT 替换确认态但保留 Outbox、超大快照拒绝、连接态只由同步层上报、关房后拒写。

### 阻塞与前置

| 步骤 | 阻塞原因 | 需要的输入 |
|---|---|---|
| 张02 执行 | 无真机/模拟器在线，且 `sync-server` 未合入 `main`（仅 `codex/sun-huawei-server` 分支） | 孙07 回显端点可访问 + 两台设备 + 服务地址 |
| 张03 | 依赖张02 实测返回 | 同上 |
| 张12 起 | `android-app/build.gradle`（李06）尚不存在；`crdt-core` 的 MergeEngine（韩11）也还没进仓库 | 李06 依赖配置、韩11 合并入口 |

> 数据层目前用 `javac` 直接验证；等李06 的 `android-app/build.gradle` 落地后，同一批源码在 Android Studio 里 `assembleDebug` 即可复现。
