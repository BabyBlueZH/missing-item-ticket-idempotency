$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$labPath = (Get-Location).Path
$mysqlExe = (Get-Command mysql.exe).Source
$mysqlBase = Split-Path (Split-Path $mysqlExe -Parent) -Parent
$serverExe = Join-Path $mysqlBase 'bin\mysqld.exe'
$runDir = Join-Path $labPath ('work\mysql-validation-' + [DateTime]::UtcNow.ToString('yyyyMMdd-HHmmss-fff'))
$dataDir = Join-Path $runDir 'data'
New-Item -ItemType Directory -Path $runDir | Out-Null
$rootPassword = ('LocalLab!a1-' + [guid]::NewGuid().ToString('N'))
$ticketPassword = ('TicketLab!a1-' + [guid]::NewGuid().ToString('N'))
$memoryName = 'LoopForgeTicket' + [guid]::NewGuid().ToString('N')
$initSql = Join-Path $runDir 'init.sql'
$schema = Get-Content -LiteralPath (Join-Path $labPath 'src\main\resources\schema.sql') -Raw
@"
ALTER USER 'root'@'localhost' IDENTIFIED BY '$rootPassword';
CREATE DATABASE IF NOT EXISTS loopforge_ticket_lab CHARACTER SET utf8mb4;
CREATE USER 'ticket_lab'@'localhost' IDENTIFIED BY '$ticketPassword';
GRANT SELECT, INSERT ON loopforge_ticket_lab.* TO 'ticket_lab'@'localhost';
USE loopforge_ticket_lab;
$schema
"@ | Set-Content -LiteralPath $initSql -Encoding ascii
$server = $null
try {
    $initializeLog = Join-Path $runDir 'initialize.log'
    & $serverExe --no-defaults --initialize-insecure --console "--basedir=$mysqlBase" "--datadir=$dataDir" 2>&1 | Set-Content -LiteralPath $initializeLog
    if ($LASTEXITCODE -ne 0) { Get-Content -LiteralPath $initializeLog; throw 'MySQL initialization failed' }
    $stdout = Join-Path $runDir 'server.out.log'
    $stderr = Join-Path $runDir 'server.err.log'
    $server = Start-Process -FilePath $serverExe -ArgumentList @(
        '--no-defaults', '--console', ('--basedir="' + $mysqlBase + '"'), ('--datadir="' + $dataDir + '"'),
        '--skip-networking', '--shared-memory', "--shared-memory-base-name=$memoryName", '--mysqlx=OFF', ('--init-file="' + $initSql + '"')
    ) -PassThru -WindowStyle Hidden -RedirectStandardOutput $stdout -RedirectStandardError $stderr
    $ready = $false
    $env:MYSQL_PWD = $ticketPassword
    for ($attempt = 1; $attempt -le 20; $attempt++) {
        if ($server.HasExited) { break }
        $probe = & $mysqlExe --no-defaults --protocol=MEMORY --host=localhost "--shared-memory-base-name=$memoryName" --user=ticket_lab --connect-timeout=2 --ssl-mode=DISABLED --database=loopforge_ticket_lab --batch --execute='SELECT VERSION(), DATABASE(); SHOW INDEX FROM missing_item_ticket;' 2>&1
        if ($LASTEXITCODE -eq 0) {
            $ready = $true
            $probe | Set-Content -LiteralPath (Join-Path $labPath 'work\mysql-verification.log')
            $probe
            break
        }
        Start-Sleep -Milliseconds 500
    }
    if (!$ready) { $probe; Get-Content -LiteralPath $stderr -Tail 24; throw 'Isolated MySQL shared-memory connection failed' }
    Remove-Item -LiteralPath $initSql
    Remove-Item Env:MYSQL_PWD
    $env:TICKET_SHM_NAME = $memoryName
    $env:TICKET_JDBC_URL = 'jdbc:mysql://localhost/loopforge_ticket_lab?socketFactory=lab.validation.SharedMemorySocketFactory&sslMode=DISABLED&allowPublicKeyRetrieval=true'
    $env:TICKET_DB_USER = 'ticket_lab'
    $env:TICKET_DB_PASSWORD = $ticketPassword
    $env:TEMP = (New-Item -ItemType Directory -Path (Join-Path $runDir 'java-tmp')).FullName
    $env:TMP = $env:TEMP
    $mavenExe = (Get-Command mvn.cmd).Source
    $nativeJar = 'D:\MavenRepository\repository\net\java\dev\jna\jna\5.17.0\jna-5.17.0.jar'
    $platformJar = 'D:\MavenRepository\repository\net\java\dev\jna\jna-platform\5.17.0\jna-platform-5.17.0.jar'
    $bridgePath = (Resolve-Path 'work\validation-classes').Path
    $mockitoJar = 'D:\MavenRepository\repository\org\mockito\mockito-core\5.23.0\mockito-core-5.23.0.jar'
    $testOptions = @("-DargLine=-Djna.tmpdir=$($env:TEMP) -javaagent:$mockitoJar", "-Dmaven.test.additionalClasspath=$bridgePath,$nativeJar,$platformJar", '-Dsurefire.timeout=45')
    & $mavenExe -B -o -s work/maven-offline.xml @testOptions '-Dtest=TicketMySqlTest' test 2>&1 | Tee-Object -FilePath 'work\maven-integration-completed.log'
    if ($LASTEXITCODE -ne 0) { throw "Integration test command exited $LASTEXITCODE" }
    & $mavenExe -B -o -s work/maven-offline.xml @testOptions '-Dtest=TicketMySqlTest#concurrentRequestsReturnTheSameTicket' test 2>&1 | Tee-Object -FilePath 'work\maven-concurrent-completed.log'
    if ($LASTEXITCODE -ne 0) { throw "Concurrent test command exited $LASTEXITCODE" }
} finally {
    if (Test-Path -LiteralPath $initSql) { Remove-Item -LiteralPath $initSql }
    Remove-Item Env:TICKET_DB_PASSWORD -ErrorAction SilentlyContinue
    if ($server -and !$server.HasExited) {
        $env:MYSQL_PWD = $rootPassword
        $adminExe = Join-Path $mysqlBase 'bin\mysqladmin.exe'
        & $adminExe --no-defaults --protocol=MEMORY --host=localhost "--shared-memory-base-name=$memoryName" --user=root --connect-timeout=2 --ssl-mode=DISABLED shutdown 2>&1
        if ($LASTEXITCODE -ne 0 -and !$server.HasExited) { Stop-Process -Id $server.Id }
    }
    Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue
}
