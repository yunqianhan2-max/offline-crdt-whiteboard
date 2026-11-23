# 张凌昊 · 数据层与同步开发日志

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
3. 内存实现的摘要用 `PreviewPayloadHasher` 占位，**不是** CanonicalCodec。真实 ACK 校验前必须换成韩16 的实现，否则两端 hash 对不上。

### 张12 交付内容

`RoomBoardRepository` 把三条事务边界落在 SQLite：

1. **提交**：同事务“读 device_meta → 占号 counter → 生成 opId/strokeId → 写 outbox”，提交后才回调“已保存到本机”。
2. **ACK**：同事务“核对 payloadHash → 合入已确认 → 删 outbox”；查不到 pending 即 `DUPLICATE`，落库失败返回 `STORAGE_FAILED`（不谎报、不误删待发）。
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
