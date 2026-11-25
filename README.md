# 基于 CRDT 的离线实时协作白板

项目让两台手机在同一房间画画和整笔擦除，断网时继续写，重连后合并各自保存的笔迹。Android 和服务端共用纯 Java 模块 `crdt-core`。

## 在模拟器上运行 App

在 Android Studio 打开含 `settings.gradle` 的 `offline-crdt-whiteboard` 目录，使用项目自带的 Gradle Wrapper，并安装 Android SDK Platform 35。点击 **File → Sync Project with Gradle Files**。同步完成后，在顶部运行配置中选择 **协作白板**，设备选择 **Pixel_7** 或其他 API 24 及以上的模拟器，点击 **Run ▶**。

启动后进入“本机白板”。在白色画布上拖动或轻点即可书写，点“撤销上一笔”会通过共享 CRDT 撤销最近一条可见笔迹。旋转屏幕保留当前会话。此入口在内存中保存会话，正式房间的 Room 持久化和跨设备同步待接入。

在 Windows 上也可以从仓库根目录执行以下命令，生成 `android-app/build/outputs/apk/debug/android-app-debug.apk`。

```powershell
.\gradlew.bat :android-app:assembleDebug
```

## 运行已有单元测试

```powershell
.\gradlew.bat :crdt-core:test :android-app:testDebugUnitTest
```

`crdt-core` 用 Java 8 API 和字节码构建，算法代码只依赖 Java 标准库。上面的测试运行于 JVM，Gradle 在首次构建时会下载所需依赖。

工程使用 Gradle 9.5.0、Android Gradle Plugin 9.3.2 和 `compileSdk 35`，本机使用 JDK 25.0.2 构建。服务端分支使用 Spring Boot 4.0.10，已有 HTTP 探活和 WebSocket 开发回显测试。

## 接入画布、手机同步层和服务端

Android 模块已经依赖 `:crdt-core`。服务端接入时可以在其 Gradle 依赖中加入 `implementation project(':crdt-core')`。下面四行对应抬笔提交、收到快照、合并和重绘。重连时的 `local` 应从已有本地数据恢复。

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

