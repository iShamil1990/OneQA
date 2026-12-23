#Requires -Version 7.3
[CmdletBinding()]
param(
    [string] $PgBin = $env:PGBIN,
    [string] $ChromeDriverDirectory = $env:CHROMEWEBDRIVER,
    [ValidateRange(1024, 65535)] [int] $DatabasePort = 55432
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
if (!$IsWindows) { throw 'Use PowerShell 7 on Windows.' }
if (!$PgBin -or !(Test-Path -LiteralPath (Join-Path $PgBin 'initdb.exe'))) { throw 'Set PGBIN to the PostgreSQL bin directory.' }
if (!$ChromeDriverDirectory -or !(Test-Path -LiteralPath (Join-Path $ChromeDriverDirectory 'chromedriver.exe'))) {
    throw 'Set CHROMEWEBDRIVER to the directory containing chromedriver.exe.'
}
$root = Split-Path -Parent $PSScriptRoot
$work = Join-Path ([IO.Path]::GetTempPath()) ('oneqa-test-' + [guid]::NewGuid())
$database = Join-Path $work 'postgres'
$passwordFile = Join-Path $work 'pg-password'
$started = $false
$previous = @{}
foreach ($name in @('DB_URL', 'DB_USERNAME', 'DB_PASSWORD', 'CHROMEWEBDRIVER', 'PYTHONUTF8', 'ONEQA_AGENT_TOKEN')) {
    $previous[$name] = [Environment]::GetEnvironmentVariable($name)
}
New-Item -ItemType Directory -Path $work | Out-Null
Push-Location $root
try {
    $env:CHROMEWEBDRIVER = $ChromeDriverDirectory
    $env:PYTHONUTF8 = '1'
    $env:ONEQA_AGENT_TOKEN = $null
    python -B -m unittest discover -s apps/agent -v

    # A new loopback-only cluster avoids touching any installed database or Windows service.
    $env:DB_USERNAME = 'oneqa_test'
    $env:DB_PASSWORD = [guid]::NewGuid().ToString('N')
    $env:DB_URL = "jdbc:postgresql://127.0.0.1:$DatabasePort/postgres"
    Set-Content -LiteralPath $passwordFile -Value $env:DB_PASSWORD -Encoding ascii
    & "$PgBin\initdb.exe" -D $database -U $env:DB_USERNAME -E UTF8 --locale=C --auth=scram-sha-256 "--pwfile=$passwordFile"
    Remove-Item -LiteralPath $passwordFile
    & "$PgBin\pg_ctl.exe" -D $database -l "$work\postgres.log" -w -o "-h 127.0.0.1 -p $DatabasePort" start
    $started = $true
    Set-Location apps/backend
    mvn -B --no-transfer-progress verify
} finally {
    Pop-Location
    foreach ($entry in $previous.GetEnumerator()) {
        [Environment]::SetEnvironmentVariable($entry.Key, $entry.Value)
    }
    if ($started) { & "$PgBin\pg_ctl.exe" -D $database -w -m fast stop }
    Remove-Item -LiteralPath $work -Recurse -Force
}
