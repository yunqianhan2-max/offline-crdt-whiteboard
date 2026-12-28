# CoBoard 原版网页投屏

答辩时可以在本机 Chrome 或 Edge 中显示手机或模拟器上的 CoBoard。点击和拖动会通过 scrcpy 传回 Android。网页中的「Android 返回」对应设备返回键。

## 启动

1. 安装 Node.js 22 或更新版本和 Android SDK Platform-Tools。使用 `adb devices` 确认目标设备显示为 `device`。
2. 下载 [官方 scrcpy 5.2 发布包](https://github.com/Genymobile/scrcpy/releases/tag/v5.2)，将其中的 `scrcpy-server` 文件解压到本机。
3. 在目标手机或模拟器上打开 CoBoard。在仓库根目录启动投屏服务。

    ```powershell
    node .\deploy\scrcpy-web\server.mjs --scrcpy-server 'C:\tools\scrcpy\scrcpy-server'
    ```

4. 打开终端显示的地址，默认是 [http://127.0.0.1:18788/](http://127.0.0.1:18788/)。直接点击画面，或按住鼠标拖动进行滑动和绘画。演示结束后，在终端按 `Ctrl+C` 停止。

多台设备同时连接时，用 `--device <序列号>` 选定目标。ADB 位于自定义路径时，用 `--adb <adb.exe 路径>`。端口冲突时，用 `--port 18789`。

服务监听本机回环地址，画面包含选定设备的整个屏幕。多个本机标签页会看到同一台设备。触控期间由一个标签页控制。视频通过 WebCodecs 播放。 [scrcpy 协议说明](https://github.com/Genymobile/scrcpy/blob/v5.2/doc/develop.md)
