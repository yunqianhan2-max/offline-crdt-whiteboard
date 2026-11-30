# 李26 · 候选 APK 构建

候选包使用可追溯的 Debug 构建，任务会把 APK 和 SHA-256 写入 dist/。正式包需要组长提供同一发布签名的 keystore 参数。

## 候选包

在仓库根目录运行：

    .gradlew.bat :android-app:packageCandidate -PwhiteboardServerUrl=http://服务地址:8080

输出文件：

    dist/whiteboard-1.0.0-rc.1-debug.apk
    dist/whiteboard-1.0.0-rc.1-debug.apk.sha256

记录构建使用的 Git SHA、服务地址和 SHA-256，再交给双机演练人员。

## 正式签名包

正式包构建需要四个 Gradle 参数。PowerShell 可将它们写在同一行：

    .gradlew.bat :android-app:assembleRelease -PwhiteboardServerUrl=http://服务地址:8080 -PwhiteboardVersionName=1.0.0 -PreleaseStoreFile=keystore路径 -PreleaseStorePassword=keystore密码 -PreleaseKeyAlias=key别名 -PreleaseKeyPassword=key密码

没有完整签名参数时，Release 变体不会声明发布签名，避免把 Debug 签名误当正式包。
