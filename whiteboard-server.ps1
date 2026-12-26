# Starts the server for Android emulator development with a private MySQL 8 instance.
[CmdletBinding()]
param([switch]$Stop, [switch]$Lan, [string]$MySqlBin)

$ErrorActionPreference = 'Stop'
$repo = $PSScriptRoot
$state = Join-Path $env:LOCALAPPDATA 'BTBU\WhiteboardServer'
$dbDir = Join-Path $state 'mysql'
$jar = Join-Path $state 'whiteboard-server.jar'
$dbPort = 13316
$bindAddress = if ($Lan) { '0.0.0.0' } else { '127.0.0.1' }
[void][IO.Directory]::CreateDirectory($state)

function Read-LocalSecret([string]$name) {
    $path = Join-Path $state "$name.dpapi"
    if (!(Test-Path -LiteralPath $path)) {
        $secret = ConvertTo-SecureString ([guid]::NewGuid().ToString('N')) -AsPlainText -Force
        $encrypted = ConvertFrom-SecureString $secret
        [IO.File]::WriteAllText("$path.new", $encrypted)
        [IO.File]::Move("$path.new", $path)
    }
    $secure = ConvertTo-SecureString ([IO.File]::ReadAllText($path))
    return [Net.NetworkCredential]::new('', $secure).Password
}

function Find-ManagedProcess([string]$pidName, [string]$exe, [string]$argument) {
    $file = Join-Path $state $pidName
    if (Test-Path -LiteralPath $file) {
        $number = [int]([IO.File]::ReadAllText($file).Trim())
        $process = Get-CimInstance Win32_Process -Filter "ProcessId=$number AND Name='$exe'"
        if ($process -and $process.CommandLine -and $process.CommandLine.Contains($argument)) {
            return Get-Process -Id $number
        }
    }
}

function Assert-PortFree([int]$port) {
    $listeners = [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners()
    if ($listeners.Port -contains $port) { throw "Port $port is already in use. Its current owner was left running." }
}

function Wait-Ready($process, [scriptblock]$probe, [string]$logFile) {
    for ($attempt = 0; $attempt -lt 60; $attempt++) {
        if ($process.HasExited) { throw "Process exited with code $($process.ExitCode). See $logFile" }
        if (& $probe) { return }
        Start-Sleep -Milliseconds 500
    }
    throw "Startup timed out. See $logFile"
}

function Test-Server {
    try {
        $client = [Net.WebClient]::new()
        $client.Proxy = $null
        return (($client.DownloadString('http://127.0.0.1:8080/healthz') | ConvertFrom-Json).status -eq 'UP')
    } catch { return $false } finally { if ($client) { $client.Dispose() } }
}

function Get-MySqlBin {
    if ($MySqlBin) { return (Resolve-Path -LiteralPath $MySqlBin).Path }
    $command = Get-Command mysqld.exe -ErrorAction SilentlyContinue
    if ($command) { return (Split-Path $command.Source) }
    $install = Get-ChildItem "$env:ProgramFiles\MySQL\MySQL Server 8*\bin\mysqld.exe" -ErrorAction SilentlyContinue |
        Sort-Object FullName -Descending | Select-Object -First 1
    if ($install) { return $install.DirectoryName }
    throw 'Install MySQL Server 8 or pass -MySqlBin with the path to its bin directory.'
}

$lock = [IO.File]::Open((Join-Path $state 'launcher.lock'), 'OpenOrCreate', 'ReadWrite', 'None')
$originalPassword = $env:MYSQL_PWD
$originalDbPassword = $env:WHITEBOARD_DB_PASSWORD
$originalLocalState = $env:WHITEBOARD_LOCAL_STATE
try {
    $server = Find-ManagedProcess 'app.pid' 'java.exe' $jar
    $db = Find-ManagedProcess 'mysql.pid' 'mysqld.exe' $dbDir
    if ($Stop) {
        if ($server) {
            $shutdownRequest = Join-Path $state "shutdown-$($server.Id).request"
            [IO.File]::WriteAllText($shutdownRequest, '')
            if (!$server.WaitForExit(45000)) {
                $server.Kill()
                $server.WaitForExit()
            }
            Remove-Item -LiteralPath $shutdownRequest -ErrorAction SilentlyContinue
        }
        if ($db) {
            $bin = Get-MySqlBin
            $env:MYSQL_PWD = Read-LocalSecret 'shutdown'
            & (Join-Path $bin 'mysqladmin.exe') --no-defaults --protocol=tcp '--host=127.0.0.1' "--port=$dbPort" --user=wb_shutdown shutdown
            if ($LASTEXITCODE -ne 0 -or !$db.WaitForExit(30000)) { throw 'MySQL shutdown failed.' }
        }
        Write-Output 'Whiteboard server stopped. Room data is kept on disk.'
        return
    }
    if ($server) {
        if (!(Test-Server)) { throw "The server is running but unhealthy. Check $state\server.log." }
        $runningBind = [IO.File]::ReadAllText((Join-Path $state 'bind-address'))
        if ($bindAddress -ne $runningBind) { throw "Server already bound to $runningBind. Run with -Stop before changing its bind address." }
        Write-Output "Whiteboard is ready at http://127.0.0.1:8080 (bound to $runningBind)."
        return
    }
    Assert-PortFree 8080
    if (!$db) { Assert-PortFree $dbPort }
    $bin = Get-MySqlBin
    $mysqld = Join-Path $bin 'mysqld.exe'
    $mysql = Join-Path $bin 'mysql.exe'
    $java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\java.exe' } else { (Get-Command java.exe).Source }

    Push-Location $repo
    try {
        & .\gradlew.bat --configure-on-demand :sync-server:bootJar
        if ($LASTEXITCODE -ne 0) { throw 'Gradle could not build the sync server.' }
        $built = @(Get-ChildItem 'sync-server/build/libs/sync-server-*.jar' -Exclude '*-plain.jar')
        if ($built.Count -ne 1) { throw 'Expected one Spring Boot jar in sync-server/build/libs.' }
        Copy-Item -LiteralPath $built[0].FullName -Destination $jar -Force
    } finally { Pop-Location }

    $password = Read-LocalSecret 'whiteboard'
    if (!$db) {
        if (!(Test-Path -LiteralPath $dbDir)) {
            $stage = Join-Path $state ('init-' + [guid]::NewGuid().ToString('N'))
            & $mysqld --no-defaults --initialize "--datadir=$stage" "--log-error=$state\initialize.log"
            if ($LASTEXITCODE -ne 0) { throw "MySQL initialization failed. See $state\initialize.log" }
            [IO.Directory]::Move($stage, $dbDir)
        }
        $shutdownPassword = Read-LocalSecret 'shutdown'
        $bootstrap = Join-Path $state 'bootstrap.sql'
        $sql = @(
            'CREATE DATABASE IF NOT EXISTS whiteboard;'
            "CREATE USER IF NOT EXISTS 'whiteboard'@'127.0.0.1' IDENTIFIED BY '$password';"
            "GRANT ALL ON whiteboard.* TO 'whiteboard'@'127.0.0.1';"
            "CREATE USER IF NOT EXISTS 'wb_shutdown'@'127.0.0.1' IDENTIFIED BY '$shutdownPassword';"
            "GRANT SHUTDOWN ON *.* TO 'wb_shutdown'@'127.0.0.1';"
        )
        $dbLog = Join-Path $state 'mysql.log'
        [IO.File]::WriteAllLines($bootstrap, $sql, [Text.Encoding]::ASCII)
        try {
            $dbArgs = @('--no-defaults','--no-monitor','--mysqlx=OFF','--skip-name-resolve','--bind-address=127.0.0.1',
                "--port=$dbPort", ('--datadir="' + $dbDir + '"'), ('--init-file="' + $bootstrap + '"'),
                ('--pid-file="' + (Join-Path $state 'mysql.pid') + '"'), ('--log-error="' + $dbLog + '"'))
            $db = Start-Process $mysqld -ArgumentList $dbArgs -WindowStyle Hidden -PassThru
            $env:MYSQL_PWD = $password
            Wait-Ready $db {
                $ErrorActionPreference = 'Continue'
                $null = & $mysql --no-defaults --protocol=tcp --connect-timeout=1 '--host=127.0.0.1' "--port=$dbPort" --user=whiteboard whiteboard -e 'SELECT 1' 2>$null
                $LASTEXITCODE -eq 0
            } $dbLog
        } catch {
            if ($db -and !$db.HasExited) { $db.Kill(); $db.WaitForExit() }
            throw
        } finally { Remove-Item -LiteralPath $bootstrap -ErrorAction SilentlyContinue; $env:MYSQL_PWD = $originalPassword }
    }
    $env:WHITEBOARD_DB_PASSWORD = $password
    $env:WHITEBOARD_LOCAL_STATE = $state
    $serverLog = Join-Path $state 'server.log'
    $appArgs = @('-jar', ('"' + $jar + '"'), '--spring.profiles.active=local-mysql',
        "--server.address=$bindAddress", '--server.port=8080', '--spring.datasource.username=whiteboard',
        "--spring.datasource.url=jdbc:mysql://127.0.0.1:$dbPort/whiteboard")
    $server = Start-Process $java -ArgumentList $appArgs -WorkingDirectory $state -WindowStyle Hidden -PassThru `
        -RedirectStandardOutput $serverLog -RedirectStandardError (Join-Path $state 'server.err.log')
    [IO.File]::WriteAllText((Join-Path $state 'app.pid'), [string]$server.Id)
    [IO.File]::WriteAllText((Join-Path $state 'bind-address'), $bindAddress)
    Wait-Ready $server { Test-Server } $serverLog
    Write-Output "Whiteboard is ready at http://127.0.0.1:8080 (bound to $bindAddress). Data and logs: $state"
} finally {
    $env:MYSQL_PWD = $originalPassword
    $env:WHITEBOARD_DB_PASSWORD = $originalDbPassword
    $env:WHITEBOARD_LOCAL_STATE = $originalLocalState
    $lock.Dispose()
}
