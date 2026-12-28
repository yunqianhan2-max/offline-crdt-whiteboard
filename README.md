# 基于 CRDT 的离线实时协作白板

项目让两台手机在同一房间画画和整笔擦除，断网时继续写，重连后合并各自保存的笔迹。Android 和服务端共用纯 Java 模块 `crdt-core`。

## 在模拟器上运行 App

在 Android Studio 打开含 `settings.gradle` 的 `offline-crdt-whiteboard` 目录，使用项目自带的 Gradle Wrapper，并安装 Android SDK Platform 35。点击 **File → Sync Project with Gradle Files**。同步完成后，在顶部运行配置中选择 **协作白板**，设备选择 **Pixel_7** 或其他 API 24 及以上的模拟器，点击 **Run ▶**。

启动后点“创建本机房间”，在白板上选择笔色和线宽，再拖动或轻点书写。点“撤销上一笔”会提交整笔擦除。出现“已保存到本机”后，即使结束应用进程，也能用房间码恢复房间和画面。本机试写使用独立的 Room 文件库。

在 Windows 上也可以从仓库根目录执行以下命令，生成 `android-app/build/outputs/apk/debug/android-app-debug.apk`。

```powershell
.\gradlew.bat :android-app:assembleDebug
```

## 在浏览器里演示 Android 原版

可以将手机或模拟器里的 CoBoard 实时投屏到本机浏览器，再通过网页点击和拖动。见 [scrcpy 网页投屏说明](deploy/scrcpy-web/README.md)。

## 启动联网房间

**使用团队公网服务。** 在 Android Studio 选择“协作白板”运行配置并点击 **Run**，App 默认连接 `https://47.76.151.230`。第一台设备点“创建联网房间”，另一台输入房间码并点“按码加入联网房间”。房间码只在创建它的服务上有效。联机时客户端凭服务端签发的房间凭证访问画布。升级既有部署时，请先更新服务端和 Nginx 配置，再更新手机端。
正式包使用 HTTPS。自建服务可在构建时指定 `-PwhiteboardServerUrl=https://白板服务域名`，由 Nginx 提供匹配该域名的受信任证书。

**Windows 本机模拟器。** 安装 JDK 和 MySQL Server 8 后，在仓库根目录的 PowerShell 运行：

```powershell
.\whiteboard-server.ps1
```

看到 `Whiteboard is ready` 后即可关闭终端。使用 `-PwhiteboardServerUrl=http://10.0.2.2:8080` 构建并安装模拟器调试包，再在 App 点“创建联网房间”或按码加入。脚本构建正式服务，在后台启动专用 MySQL（本机 `13316` 端口）和白板服务（本机 `8080` 端口）。本机 Gradle 使用 JDK 21。首次运行会初始化数据库并生成仅当前 Windows 用户能解密的业务口令。数据和日志位于 `%LOCALAPPDATA%\BTBU\WhiteboardServer`。重启电脑后再运行同一条命令，原有房间仍可按码打开。MySQL 安装在自定义位置时可传 `-MySqlBin 'D:\MySQL\bin'`。

可以用 `Invoke-RestMethod http://127.0.0.1:8080/healthz` 检查状态，成功时 `status` 为 `UP`。运行 `.\whiteboard-server.ps1 -Stop` 可停止这两个进程。更新服务端代码后，先停止再启动即可使用新版本。

**多人共用一台电脑上的服务。** 在可信局域网中选一台主机。Windows 启动脚本默认只监听本机，主机执行以下命令切换到局域网监听：

```powershell
.\whiteboard-server.ps1 -Stop
.\whiteboard-server.ps1 -Lan
```

主机防火墙需允许该局域网访问 TCP 8080。各设备都用主机的同一个局域网地址构建并安装调试包：

```powershell
.\gradlew.bat :android-app:assembleDebug -PwhiteboardServerUrl=http://192.168.1.10:8080
```

把示例 IP 换成运行服务的电脑局域网地址。

**已有团队 MySQL 的主机（含 macOS 和 Linux）。** 在启动终端设置 `WHITEBOARD_DB_URL`、`WHITEBOARD_DB_USER` 和 `WHITEBOARD_DB_PASSWORD`，指向专用业务库及有建表权限的账号，再运行 `./gradlew :sync-server:bootRun`（Windows 使用 `.\gradlew.bat`）。Flyway 在首次启动时建表。等待服务就绪后再进房，首次快照写入手机后可以离线重开缓存房间。

## 运行已有单元测试

```powershell
.\gradlew.bat :crdt-core:test :android-app:testDebugUnitTest
```

`crdt-core` 使用 Java 8 API 和字节码，合并算法使用标准库，协议编解码和摘要编码使用 Gson。上面的测试运行于 JVM，Gradle 在首次构建时会下载所需依赖。

工程使用 Gradle 9.5.0、Android Gradle Plugin 9.3.3 和 `compileSdk 35`，本机使用 JDK 25.0.2 构建。主线已包含 Spring Boot 4.0.10 服务、房间 REST、正式 WebSocket 和 MySQL 持久化。进入联网房间后，Android 会先保存快照，再按操作计数发送 Room 中的待发笔迹和擦除操作。服务端提交事务后返回 ACK，手机按房间和原操作号清除待发记录。断线期间仍可编辑已缓存的房间，重连后按原操作号补发。

11 月 30 日，两台 Android 模拟器验证了首笔同步、断网分别编辑及重连后的完整状态摘要。红米和华为在房间 74 的两份本地库与服务器快照也已逐笔核对。[模拟器离线记录](docs/tests/concurrent-offline.md) · [实体手机记录](docs/tests/phone-lan.md)

## 在 USB 真机上运行完整测试

在 Windows 上连接已授权的 Android 手机，从仓库根目录执行 `./test-android-device.ps1`。连接多台时用 `-Serial` 选择，如端口被占用可用 `-Port 18371`。该入口构建 App、测试包及开发回显服务，以 USB 将手机上的本地端口连到该服务，覆盖安装后执行完整 AndroidJUnitRunner。运行结果保存到 `build/device-test.log`，脚本结束时关闭本次回显服务并释放映射。手机如弹出安装确认，请分别确认主应用和测试包。

通过 Android Studio 单独运行网络测试时，用 instrumentation 参数 `baseUrl` 指定手机可达的 **dev-echo** 地址。模拟器默认的 `10.0.2.2` 只在模拟器上访问宿主机。联网房间及 MySQL 的启动方式见上文。

12 月 3 日已在荣耀 HLK-AL00 上通过 20 项设备测试。[课程验收与复现步骤](docs/tests/acceptance.md) · [调研记录](docs/research.md) · [部署手册](docs/deployment.md)

## 接入画布、手机同步层和服务端

Android 和服务端模块都依赖 `:crdt-core`。下面的示例演示抬笔提交、合并快照和取得绘制顺序。重连时的 `local` 应从已有本地数据恢复。

```java
import java.util.Collection;
import java.util.List;

import cn.edu.btbu.whiteboard.core.BoardState;
import cn.edu.btbu.whiteboard.core.InkDelta;
import cn.edu.btbu.whiteboard.core.InkStroke;
import cn.edu.btbu.whiteboard.core.MergeEngine;

class BoardMergeExample {
    static List<InkStroke> mergeForDisplay(
            BoardState local, InkStroke stroke, Collection<InkStroke> allStrokes,
            Collection<String> tombstones, long maxSeenCounter) {
        String roomId = local.getRoomId();
        local = MergeEngine.apply(local, InkDelta.add(roomId, stroke));
        BoardState snapshot = MergeEngine.fromSnapshot(
                roomId, allStrokes, tombstones, maxSeenCounter);
        return MergeEngine.merge(local, snapshot).getVisibleStrokes();
    }
}
```

- **李康**将触点转换成逻辑坐标，抬笔时构造 `PendingStroke` 并交给 `BoardRepository`，画布按 `BoardSnapshot.visibleStrokes()` 的顺序绘制。
- **孙华为**将同房间的增量交给 `MergeEngine.apply`，用完整笔迹、擦除标记和房间计数生成快照。业务数据和去重记录提交后再回 ACK。
- **张凌昊**在 Room 事务中分配计数、保存业务行和待发操作。重连后用 `MergeEngine.merge` 合并本地与快照，再按原操作号补发。

消息字段、时序和样本的预期画面见[同步协议](docs/protocol.md)。可直接使用[新增笔迹](docs/fixtures/add-stroke.json)、[整笔擦除](docs/fixtures/erase-strokes.json)和[房间快照](docs/fixtures/room-snapshot.json)进行核对。

