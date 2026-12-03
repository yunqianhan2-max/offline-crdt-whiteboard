# 李24–李25 · 白板页面回归

这份记录对应页面切房、旋转、取消手势和画布尺寸回归。自动化用例验证输入采集和逻辑坐标换算，实体设备表格在正式 APK 双机复跑时填写。

## 自动化检查

| 用例 | 覆盖 | 结果 |
|---|---|---|
| BoardScreenTest.canceledWritingDoesNotSubmit | 取消书写不产生提交 | 已编译，待设备执行 |
| BoardScreenTest.relativeCoordinatesStayStableAcrossCanvasSizes | 300×300 和 600×600 画布映射到相同逻辑坐标 | 已编译，待设备执行 |
| BoardScreenTest.touchOutsidePaperDoesNotCreateStroke | 画布外触摸不产生笔迹 | 已编译，待设备执行 |
| LocalInkViewEraserTest.canceledEraserDoesNotSubmitAndPenStillWorks | 取消橡皮擦不提交，随后书写仍可用 | 已编译，待设备执行 |
| LocalRoomPersistenceTest.roomCodeStrokesAndEraseSurviveClosingAndReopeningDatabase | 房间隔离和重开恢复 | 通过 |

复跑命令是 .gradlew.bat :android-app:assembleDebugAndroidTest 和 .gradlew.bat :android-app:connectedDebugAndroidTest。

## 实体设备记录

| 项 | A 设备 | B 设备 |
|---|---|---|
| 型号 / Android 版本 | 待实测 | 待实测 |
| 分辨率 | 待实测 | 待实测 |
| APK Git SHA | 待实测 | 待实测 |
| 房间码 | 待实测 | 待实测 |
| T01 同房书写与点画 | 待实测 | 待实测 |
| T08 切房 / 旋转 / 取消 | 待实测 | 待实测 |
| 截图和录像路径 | 待实测 | 待实测 |

## 通过标准

- 取消书写不会增加笔迹数或待发数。
- 同一相对位置在两种画布尺寸下生成相同的 0–1000 逻辑坐标。
- 切换房间后，旧房间的笔迹不会出现在新房间。
- 旋转屏幕后，当前房间、笔迹和连接状态仍能恢复。
- 两台设备在同一房间分别书写一笔和点画后，双方画面和状态摘要一致。
