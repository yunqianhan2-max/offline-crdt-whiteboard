# 设备与证据索引

> 步骤号：张25。主责：张凌昊；协作：李康。
> 目标：把 T05、T09 等本机用例的设备、版本、日志和录屏登记成一张可查的索引，交韩云倩纳入总验收。

## 状态

| 项 | 值 |
|---|---|
| 执行状态 | **待最终 APK 双机复跑**；下方版本与设备信息留空，实测时填写 |
| 依赖 | 李29（正式 APK）、李30（双机录像）、张24（性能数据） |

## 版本基线

| 项 | 值 |
|---|---|
| APK 文件 | 待实测（`dist/whiteboard-1.0.0.apk`） |
| versionName / versionCode | 待实测 |
| APK SHA-256 | 待实测 |
| 安卓源码 Git SHA | 待实测 |
| 服务端版本 / Git SHA | 待实测 |
| 服务地址（局域网 IP:端口） | 待实测 |

## 设备清单

| 角色 | 型号 | 系统版本 | 分辨率 | 序列号 | 备注 |
|---|---|---|---|---|---|
| A | 待实测 | 待实测 | 待实测 | 待实测 | |
| B | 待实测 | 待实测 | 待实测 | 待实测 | 与 A 的 deviceId 必须不同 |

## 用例证据索引

| 用例 | 内容 | 证据位置 | 结果 |
|---|---|---|---|
| T01 | 同房书写与点画 | 待实测 | 待实测 |
| T03 | 离线后双方各自修改 | 待实测 | 待实测 |
| T04 | 擦除与旧笔迟到 | 待实测 | 待实测 |
| **T05** | 离线强停重开 | 本文「T05 证据」 | 待实测 |
| T06 | ACK 丢失重发 | `docs/tests/server-recovery.md`（服务端侧已测） | 见该文 |
| T07 | 快照交接与服务重启 | `docs/tests/server-recovery.md`（服务端侧已测） | 见该文 |
| T08 | 切房 / 旋转 / 取消手势 | 李24、李25 | 待实测 |
| **T09** | 书写途中断网 | 本文「T09 证据」 | 待实测 |
| T10 | 事务异常与输入边界 | `docs/tests/server-recovery.md` + 张11 仪器测试 | 见该文 |
| N01 / N03 | 在线延迟与重连耗时 | `docs/tests/network-performance.md` | 待实测 |

## T05 证据

- 步骤与记录表：[force-stop.md](force-stop.md)
- 自动化先验（真机仪器测试）：
  `android-app/src/androidTest/java/cn/edu/btbu/whiteboard/data/RoomRecoveryTest.java`
- 录像：`docs/tests/evidence/<日期>/t05-*.mp4`（待填）
- 截图：强停前（含待发 3）、重开后（含待发 3）、B 端最终三笔（待填）
- 日志：`force-stop` 命令输出、重开后的 outbox 行数与 opId（待填）

## T09 证据

- 步骤与记录表：[touch-network.md](touch-network.md)
- 录像：`docs/tests/evidence/<日期>/t09-*.mp4`（待填）
- 截图：断网时 A、恢复后 A/B（待填）
- 日志：抬笔到落库耗时、补发 opId（待填）

## 已在代码层固定的自动化证据

| 测试 | 覆盖 | 运行方式 |
|---|---|---|
| `BoardRepositoryContractTest`（13） | 接口契约、ACK 幂等、REJECT 草稿、擦除分批 | `:android-app:testDebugUnitTest` |
| `RoomBoardRepositoryTest`（13） | 五表事务、快照、ACK/REJECT、容量 | 同上 |
| `ProtocolCodecTest`（13） | JOIN/SNAPSHOT/UPDATE/ACK 字段与边界 | 同上 |
| `SyncClientTest`（20） | 补发、缓冲、超时、切房隔离、重连 | 同上 |
| `ReconnectPolicyTest`（4） | 退避序列与抖动 | 同上 |
| `RoomApiTest`（6） | 建房/查房解析与房间码校验 | 同上 |
| `RoomTransactionTest`（4） | 计数/待发/笔迹整体回滚 | `connectedDebugAndroidTest` |
| `RoomRecoveryTest`（2） | 强停重开后的持久化恢复 | `connectedDebugAndroidTest` |

## 提交说明

本索引只登记**实测可查**的信息；标「待实测」的字段在双机复跑后补齐，不用估算值占位。
