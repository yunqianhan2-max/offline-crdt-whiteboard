[CmdletBinding()]
param(
    [string]$Serial,
    [string]$Adb = "adb",
    [ValidateRange(1024, 65535)][int]$Port = 18081
)
$ErrorActionPreference = "Stop"
Push-Location $PSScriptRoot
$server = $null
$forwarded = $false
try {
    if ($Adb -eq "adb" -and !(Get-Command adb -ErrorAction SilentlyContinue)) {
        $sdk = $env:ANDROID_HOME
        if (!$sdk -and (Test-Path local.properties)) {
            $sdk = ((Get-Content local.properties | Where-Object { $_ -like 'sdk.dir=*' }) -replace '^sdk.dir=', '') -replace '\\:', ':' -replace '\\\\','\'
        }
        $Adb = Join-Path $sdk "platform-tools/adb.exe"
    }
    $devices = @(& $Adb devices | ForEach-Object { if ($_ -match '^(\S+)\s+device$') { $Matches[1] } })
    if (!$Serial -and $devices.Count -eq 1) { $Serial = $devices[0] }
    if (!$Serial -or $Serial -notin $devices) { throw "Select an authorized device with -Serial. Run adb devices first." }
    & .\gradlew.bat :android-app:assembleDebug :android-app:assembleDebugAndroidTest :sync-server:bootJar
    if ($LASTEXITCODE) { throw "Gradle build failed." }
    $jar = @(Get-ChildItem sync-server/build/libs/*.jar | Where-Object Name -NotLike '*-plain.jar')
    if ($jar.Count -ne 1) { throw "Expected one Spring Boot server jar." }
    # Start the actual JVM. Oracle's javapath launcher can leave its child running.
    $jdk = $env:JAVA_HOME
    if (!$jdk) {
        $settings = & java '-XshowSettings:properties' '-version' 2>&1
        $jdk = ($settings | Select-String 'java\.home\s*=\s*(.+)' | Select-Object -First 1).Matches.Groups[1].Value.Trim()
    }
    $server = Start-Process (Join-Path $jdk 'bin/java.exe') -ArgumentList @('-jar', ('"' + $jar[0].FullName + '"'), '--spring.profiles.active=dev-echo', '--server.address=127.0.0.1', "--server.port=$Port") -WindowStyle Hidden -PassThru -RedirectStandardOutput build/device-echo.out.log -RedirectStandardError build/device-echo.err.log
    $ready = $false
    for ($i = 0; $i -lt 40; $i++) {
        if ($server.HasExited) { throw "Echo service exited. See build/device-echo.out.log." }
        if (Select-String -Quiet -Pattern 'Started .*Application' -LiteralPath build/device-echo.out.log) {
            $ready = (Invoke-RestMethod "http://127.0.0.1:$Port/healthz").status -eq 'UP'
            if ($ready) { break }
        }
        Start-Sleep -Milliseconds 500
    }
    if (!$ready) { throw "Echo service failed to start. See build/device-echo.out.log." }
    & $Adb -s $Serial reverse --no-rebind "tcp:$Port" "tcp:$Port"
    if ($LASTEXITCODE) { throw "USB reverse failed. Select an unused -Port." }
    $forwarded = $true
    foreach ($apk in @('android-app/build/outputs/apk/debug/android-app-debug.apk','android-app/build/outputs/apk/androidTest/debug/android-app-debug-androidTest.apk')) {
        & $Adb -s $Serial install -r -t $apk
        if ($LASTEXITCODE) { throw "Install failed for $apk. Check the phone's install prompt." }
    }
    $log = @(& $Adb -s $Serial shell am instrument -w -e baseUrl "http://127.0.0.1:$Port" cn.edu.btbu.whiteboard.test/androidx.test.runner.AndroidJUnitRunner | Tee-Object -FilePath build/device-test.log)
    $log | Out-Host
    if ($LASTEXITCODE -or !($log -match '^OK \([1-9]\d* tests?\)')) { throw "Device tests failed. See build/device-test.log." }
} finally {
    if ($forwarded) { & $Adb -s $Serial reverse --remove "tcp:$Port" }
    if ($server -and !$server.HasExited) { $server.Kill(); $server.WaitForExit() }
    Pop-Location
}
