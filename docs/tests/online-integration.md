# 在线协作与断线合并联调记录

## 2026-11-30 韩19 · 从发送端落笔到对端重绘

在合并提交 `d1e4cb6` 上，两台独立的 Pixel 7 模拟器（Android API 35）安装同一个调试 APK，使用各自的 Room 文件库。正式 Spring Boot 服务连接独立 MySQL 8.0 测试实例。A 从房间页点“创建联网房间”，B 输入房间码 `UVAC65` 加入。两端收到首次快照后均显示 0 笔、待发 0 条。以下为北京时间。

1. A 在画布左上方画一条墨绿线。首笔的 `strokeId` 为 `34937993-1b52-46c5-b4f4-29223ee03647`。
2. 14:21:14，在正式 WebSocket 服务返回给 A 的连接上记录到 ACK。MySQL 的 `accepted_update` 随后查到相同的房间和操作号。

   ```json
   {"version":1,"type":"ACK","roomId":"101","opId":"a7d811b5-feec-4a1e-8f39-d2945ddcb214:1"}
   ```

3. 14:21:16，两端界面均显示“1 笔”和“已连接 · 待发 0 条”。分别读取两个 Room 库，均查到上述笔迹号，待发表均为空。对两张截图取同一画纸区域比较，RGB 字节逐像素一致。[A 的首笔](evidence/2026-11-30/room-101/first-a.png) · [B 的首笔](evidence/2026-11-30/room-101/first-b.png)

同房间继续进行了并发叠写、断网补发和擦除后的旧操作重放。[韩20 实测结果、快照和复核方法](concurrent-offline.md)

本次回归通过 28 项共享核心 JVM 测试、78 项 Android JVM 测试、2 项服务端单测和 18 项服务端集成测试。设备测试首次执行时，`RoomRecoveryTest` 把新增操作号传给擦除接口。改为从已保存的 ADD 读取原笔迹号后，在 API 35 模拟器上配合 `dev-echo` 运行完整设备测试，13 项全部通过。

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

两台实体手机的局域网验收待做。用 `-PwhiteboardServerUrl=http://<电脑局域网IP>:8080` 构建调试包，在同一网络中安装到两台手机。从房间页重走上述首笔同步和韩20的断网流程，留存真机型号、房间号、原始操作号、ACK、两端待发数和最终画面。
