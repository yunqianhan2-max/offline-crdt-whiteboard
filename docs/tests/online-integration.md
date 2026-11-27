# 在线协作与断线合并联调记录

## 2026-11-27 集成验证

本次集成了孙华为的服务端提交 `9a2def8`、张凌昊的 Android 接口和首次快照提交 `cead76b`，以及韩15–韩18 的共享绘制顺序、状态摘要和对照样本 `38e3979`。

- **共享算法**　28 项 JVM 测试通过。韩21 的 `ConvergenceTest` 用 6 个固定种子生成笔迹并打乱投递顺序。两台逻辑设备各自保存部分历史，再交换快照和重复增量，逐项比对完整状态、可见笔顺和 SHA-256。JUnit 用例名包含种子。
- **服务端**　2 项单元测试和 12 项集成测试通过，使用独立的 MySQL 8.0.46 测试库。新增的 `BoardWebSocketIT.sharedCodecPeersConvergeAfterOfflineInkAndAnOnlineErase` 在正式 WebSocket 上运行两个 Java 客户端。A 写第一笔并收到 ACK，B 收到广播。A 断开后新增一点，B 在线写一点并擦除第一笔。A 重连合并快照、上传离线笔，再以原操作号重发第一笔。最终两个会话和数据库的房间摘要一致，两笔可见，第一笔保持擦除，库中有四条去重记录。
- **Android**　59 项 JVM 测试通过。调试 APK 在一台 Android x86_64 模拟器上冷启动成功，10 项仪器测试通过，覆盖整板摘要与预期样本、Room 事务、本机房间重开、擦除、HTTP 探活以及开发模式中文回显。

## 从仓库根目录复跑

使用项目的 Gradle Wrapper。MySQL 集成测试需在当前进程设置 `WHITEBOARD_TEST_DB_URL`、`WHITEBOARD_TEST_DB_USER`、`WHITEBOARD_TEST_DB_PASSWORD`，指向允许建表和改约束的独立测试库。缺少测试库 URL 时，数据库用例会跳过。

```powershell
.\gradlew.bat :crdt-core:test :android-app:testDebugUnitTest :sync-server:test
.\gradlew.bat :sync-server:integrationTest --rerun-tasks
```

模拟器仪器测试包含回显用例。先构建服务端，在一个终端启动开发回显服务，另一个终端运行 Android 测试。默认模拟器地址为 `10.0.2.2:8080`。

```powershell
.\gradlew.bat :sync-server:bootJar
java -jar sync-server/build/libs/sync-server-0.1.0-SNAPSHOT.jar --spring.profiles.active=dev-echo --server.address=127.0.0.1
```

```powershell
.\gradlew.bat :android-app:connectedDebugAndroidTest
```

## 双真机验收待办

韩19 需要张17 接通手机待发队列和 ACK，李21 将联网会话接到房间页和画布，并使用孙19 的正式数据库服务。用两台手机从界面进同一房间，记录房间号、一笔操作的原始 opId、服务端 ACK、发送端待发归零、对端重绘。韩20 还需在两台手机上实测并发叠写、断网写入与擦除后的重连，再比对两端画面和摘要。
