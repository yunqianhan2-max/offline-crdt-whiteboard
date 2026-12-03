# 李26 · 候选 APK 构建

候选包使用可追溯的 Debug 构建，任务会把 APK 和 SHA-256 写入 dist/。正式包需要组长提供同一发布签名的 keystore 参数。

## 候选包

在仓库根目录运行：

    .\gradlew.bat :android-app:packageCandidate "-PwhiteboardServerUrl=http://服务地址:8080"

输出文件：

    dist/whiteboard-1.0.0-rc.1-debug.apk
    dist/whiteboard-1.0.0-rc.1-debug.apk.sha256

记录构建使用的 Git SHA、服务地址和 SHA-256，再交给双机演练人员。

## 正式签名包

在 PowerShell 中填写团队发布密钥库的绝对路径和别名，按提示输入两个密码。把示例服务地址替换为团队确认的 HTTPS 基址。

    $env:ORG_GRADLE_PROJECT_releaseStoreFile = '发布密钥库的绝对路径'
    $env:ORG_GRADLE_PROJECT_releaseKeyAlias = '发布密钥别名'
    $env:ORG_GRADLE_PROJECT_releaseStorePassword = [System.Net.NetworkCredential]::new('', (Read-Host '密钥库密码' -AsSecureString)).Password
    $env:ORG_GRADLE_PROJECT_releaseKeyPassword = [System.Net.NetworkCredential]::new('', (Read-Host '密钥密码' -AsSecureString)).Password
    .\gradlew.bat :android-app:packageFinal "-PwhiteboardServerUrl=https://服务地址" "-PwhiteboardVersionName=1.0.0"

正式包任务需要这四项签名配置。构建后关闭该 PowerShell 会话即可清除这次输入的环境变量。

输出文件：

    dist/whiteboard-1.0.0.apk
    dist/whiteboard-1.0.0.apk.sha256
