# T05 · 离线强停重开

> 步骤号：张23。主责：张凌昊；协作：李康。
> 目标：飞行模式下写三笔并确认已保存，用 `adb` 强停进程后重开，三笔与三个待发操作全部恢复，
> 联网后按原 opId 补发，对端最终可见。

## 状态

| 项 | 值 |
|---|---|
| 准备状态 | 代码已就绪：Room 持久化、Outbox、计数落库；`RoomRecoveryTest` 已写好 |
| 执行状态 | **待两台真机实测**（表格留空，不预填） |
| 关联用例 | T05；辅助 T03/T09 |

## 前置条件

1. A、B 两台真机接入同一服务；A 已进房且收到过快照（`room.initialized = true`）。
2. 同一 APK 版本；记录 `versionName` 与 Git SHA。
3. 记录执行前 A 端的 `deviceId`（设置页或日志）。

## 步骤

1. A 开启飞行模式，确认连接态变为离线/重连中。
2. A 连续写三笔，每笔抬笔后确认提示「已保存到本机」，待发数应为 3。
3. 记录三笔的 `opId` 与 `strokeId`（日志或调试面板）。
4. 执行强停：

   ```bash
   adb -s <A 序列号> shell am force-stop cn.edu.btbu.whiteboard
   ```

5. 关闭飞行模式，重新打开 App，进入同一房间，**先不要书写**。
6. 立即检查：三笔是否还在、待发数是否仍为 3、`opId` 是否与步骤 3 记录一致。
7. 等待补发完成，检查 A 待发归零、B 出现三笔。

## 记录表（实测时填写）

| 项 | 值 |
|---|---|
| A 设备 / 系统 | 待实测 |
| APK 版本 / Git SHA | 待实测 |
| deviceId | 待实测 |
| 强停前三笔 opId | 待实测 |
| 强停前待发数 | 待实测 |
| 重开后待发数 | 待实测 |
| 重开后三笔 opId 是否不变 | 待实测 |
| 重开后笔迹数 | 待实测 |
| 补发完成耗时 | 待实测 |
| B 最终笔迹数 | 待实测 |
| B 最终是否三笔齐全 | 待实测 |

## 通过标准

- 重开后**三笔与三个待发操作都在**，opId 与强停前完全一致。
- 补发使用原 opId（服务端按 opId 幂等，不产生重复笔迹）。
- B 最终收到三笔，两端状态摘要一致。

## 自动化先验

强停重开的持久化逻辑已有仪器测试覆盖（真机可跑）：

```bash
./gradlew :android-app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=cn.edu.btbu.whiteboard.data.RoomRecoveryTest
```

- `confirmedStrokeAndPendingOp_surviveReopenWithSameOpId`
- `erasureStaysHiddenAfterReopen`

## 证据

- 录屏：强停前后各一段
- `adb shell am force-stop` 命令与返回
- 重开后的截图（含待发数）
- B 端最终截图

## 备注

- 强停前务必确认提示已到「已保存到本机」，否则测的是「没存就杀」，不是 T05。
- 若重开后待发为 0，先查是否被误判为已确认（看 `outbox` 表行数）。
