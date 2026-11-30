# 服务端故障恢复与安卓联调

2026 年 11 月 30 日，使用服务端 `1f9ea83`、张凌昊的安卓分支 `235f56c` 和独立 MySQL 8.4.9 验证。两台 Android 17（API 37）模拟器各自安装同一个调试 APK，使用独立的本地数据库，经正式的 `/ws/board` 连接服务。两台实体手机的局域网验收仍待进行。

## 从界面画一笔，断网后再恢复

1. A 建房，B 输入房间码 `F9MR23` 加入，两端都显示空白。A、B 各画一笔，两端均显示两笔、待发 0 条。[A 的画面](evidence/2026-11-30/a-online.png) · [B 的画面](evidence/2026-11-30/b-online.png)
2. A 开飞行模式并关闭 Wi-Fi，再画第三笔。本机显示三笔、待发 1 条，同一时刻 B 仍是两笔、待发 0 条。[断网的 A](evidence/2026-11-30/a-offline.png) · [在线的 B](evidence/2026-11-30/b-before-offline-replay.png)
3. A 离线期间，B 又画一笔，再点“撤销上一笔”。正式服务分别回复操作号结尾为 `:3` 和 `:4` 的 ACK。A 恢复网络后自动补发，无须点重试或重新进房。抓到 A 收到的回执如下。

   ```json
   {"version":1,"type":"ACK","roomId":"31","opId":"90f56f53-d7a7-4f47-8804-ec898137135e:3"}
   ```

4. A、B 最终均显示三笔、待发 0 条。两张原图的实际画布区域（664 × 815 像素）逐像素相同。服务端留下四条笔迹、一个擦除标记和五条已接收操作，离线一笔对应的笔迹编号为 `27eb1bbc-71ae-4119-82be-eb4a8904325f`。[恢复后的 A](evidence/2026-11-30/a-recovered.png) · [恢复后的 B](evidence/2026-11-30/b-recovered.png)

首次在线绘图时，模拟器的 Wi-Fi 记录只含文件头。上面展示的是后续测试在模拟器移动数据接口收到的原始回执。三条回执均按操作号核对了数据库。[截图校验值、原始回执、房间快照与逐行查询结果](evidence/2026-11-30/room-31.json)

## 三项故障测试

- **T06，回执丢失。** 接收端测试代码丢弃第一次真实 ACK，再带原操作号重连补发。发送端收到相同的四字段 ACK，MySQL 只有一行。再发一笔作对照，同房对端接到的下一条正是新操作。[AckRecoveryIT](../../sync-server/src/test/java/cn/edu/btbu/whiteboard/server/socket/AckRecoveryIT.java)
- **T07，先入房与后入房。** 早到客户端先收空快照，再收新增。晚到客户端在第一帧就读到该笔。随后两端都收到擦除，最终完整白板摘要分别与数据库一致。[SnapshotHandoffIT](../../sync-server/src/test/java/cn/edu/btbu/whiteboard/server/socket/SnapshotHandoffIT.java)
- **T10，写库中断与无效输入。** 在测试库最后一步制造写入失败，发送端收到关闭码 1011，对端没收到这次操作。非法坐标 1001 和 65,537 字节的超限消息也没有获得 ACK。房间计数、笔迹和去重行均保持原值，用同一操作号发送合法内容后保存成功。另在模拟器实跑张11的 `RoomTransactionTest`，4 项通过，包括手机端计数、待发记录和笔迹一起回滚。[TransactionRollbackIT](../../sync-server/src/test/java/cn/edu/btbu/whiteboard/server/store/TransactionRollbackIT.java) · [张11的安卓测试源文件](https://github.com/yunqianhan2-max/offline-crdt-whiteboard/blob/235f56cb78d3e43b035e327256413bf77910be88/android-app/src/androidTest/java/cn/edu/btbu/whiteboard/data/RoomTransactionTest.java)

## 重启与复跑

停止打包好的服务进程，保留数据库，重新启动同一个 JAR。按房间码查回房间 31，两次建立新 WebSocket 并读取第一帧。两份快照字节摘要都是 `0fe985f9c583bf1721efa468e89efba1c5e3f09e4121e12b6b9d5ac17b067c89`。下面的 SQL 在重启前后各执行了一次，逐行结果相同。

```sql
SELECT room_id, room_code, max_seen_counter FROM room WHERE room_code = 'F9MR23';
SELECT stroke_id, device_id, order_counter FROM stroke WHERE room_id = 31 ORDER BY device_id, order_counter;
SELECT op_id, HEX(payload_hash) FROM accepted_update WHERE room_id = 31 ORDER BY op_id;
SELECT stroke_id FROM stroke_tombstone WHERE room_id = 31 ORDER BY stroke_id;
```

从仓库根目录设置 `WHITEBOARD_TEST_DB_URL`、`WHITEBOARD_TEST_DB_USER` 和 `WHITEBOARD_TEST_DB_PASSWORD`，指定可建表、临时加约束的独立测试库。运行 `.\gradlew.bat --configure-on-demand :crdt-core:test :sync-server:test :sync-server:integrationTest`。本次用 JDK 25、Gradle 9.6.0 及英文构建输出目录，28 项共享测试、2 项服务端单测和 18 项服务端集成测试全部通过。安卓分支另有 78 项 JVM 单测和上述 4 项设备端测试通过。
