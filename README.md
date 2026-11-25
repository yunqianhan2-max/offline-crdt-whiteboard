# 基于 CRDT 的离线实时协作白板

项目让两台手机在同一房间画画和整笔擦除，断网时继续写，重连后合并各自保存的笔迹。Android 和服务端共用纯 Java 模块 `crdt-core`。

## 运行核心测试

在 Android Studio 打开含 `settings.gradle` 的仓库根目录，选择本地 Gradle 9.5.0，在 Gradle 工具窗口运行 `:crdt-core:test`。团队的 Wrapper 合入后也可以通过 Wrapper 运行。对于已配置 Gradle 命令的电脑，在仓库根目录执行以下命令即可运行同一组测试。

```sh
gradle :crdt-core:test
```

本模块用 Java 8 API 和字节码构建，测试运行于 JVM。第一次构建需要下载 JUnit 和用于读取 JSON 样本的 Gson。算法代码只依赖 Java 标准库。

已验证的构建组合为 Gradle 9.5.0 和 JDK 25.0.2。根工程为 Android 应用和服务端分别提供 Android Gradle Plugin 9.3.2 和 Spring Boot 4.0.10 的默认版本。验证时，一个临时 Android 模块在 `compileSdk 35` 下成功调用核心 API，同一构建也通过了服务端提交 `a1228ca` 的 HTTP 探活和 WebSocket 回显测试。双机同步待正式客户端和协议服务接入后验证。

## 接入画布、手机同步层和服务端

Android 和服务端模块合入根工程后，在各自的 Gradle 依赖中加入 `implementation project(':crdt-core')`。下面四行对应抬笔保存、收到快照、合并和重绘。重连时的 `local` 应从已有本地数据恢复。

```java
local = MergeEngine.apply(local, InkDelta.add(roomId, stroke));
BoardState snapshot = MergeEngine.fromSnapshot(roomId, allStrokes, tombstones, maxSeenCounter);
local = MergeEngine.merge(local, snapshot);
List<InkStroke> bottomToTop = local.getVisibleStrokes();
```

- **李康**将触点转换成逻辑坐标，抬笔时构造 `InkStroke`，画布按 `getVisibleStrokes()` 的顺序绘制。
- **孙华为**将同房间的增量交给 `MergeEngine.apply`，用完整笔迹、擦除标记和房间计数生成快照。业务数据和去重记录提交后再回 ACK。
- **张凌昊**在 Room 事务中分配计数、保存业务行和待发操作。重连后用 `MergeEngine.merge` 合并本地与快照，再按原操作号补发。

消息字段、时序和样本的预期画面见[同步协议](docs/protocol.md)。可直接使用[新增笔迹](docs/fixtures/add-stroke.json)、[整笔擦除](docs/fixtures/erase-strokes.json)和[房间快照](docs/fixtures/room-snapshot.json)进行核对。

