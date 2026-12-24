#Requires -Version 7.3
[CmdletBinding()]
param(
    [string] $KeycloakZip,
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
$identity = $null
if ($KeycloakZip) {
    $KeycloakZip = (Resolve-Path -LiteralPath $KeycloakZip).Path
    $expected = '4e9aad1a4beed29335f2b4e0880cbf63409c9e87ec99ae2de89a44870e88b1d0'
    if ((Get-FileHash -LiteralPath $KeycloakZip -Algorithm SHA256).Hash -ne $expected) {
        throw 'Expected the original Keycloak 26.8.4 ZIP.'
    }
}
$previous = @{}
foreach ($name in @('DB_URL', 'DB_USERNAME', 'DB_PASSWORD', 'CHROMEWEBDRIVER', 'PYTHONUTF8', 'ONEQA_AGENT_TOKEN',
                    'ONEQA_KEYCLOAK_TEST', 'ONEQA_TEST_PASSWORD')) {
    $previous[$name] = [Environment]::GetEnvironmentVariable($name)
}
New-Item -ItemType Directory -Path $work | Out-Null
Push-Location $root
try {
    $env:CHROMEWEBDRIVER = $ChromeDriverDirectory
    $env:PYTHONUTF8 = '1'
    $env:ONEQA_AGENT_TOKEN = $null
    $env:ONEQA_KEYCLOAK_TEST = $null
    $env:ONEQA_TEST_PASSWORD = $null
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
    if ($KeycloakZip) {
        Write-Host 'Starting temporary Keycloak on loopback'
        tar.exe -xf $KeycloakZip -C $work
        $kc = Join-Path $work 'keycloak-26.8.4'
        $import = New-Item -ItemType Directory -Force -Path "$kc\data\import"
        $env:ONEQA_TEST_PASSWORD = [guid]::NewGuid().ToString('N')
        $template = Get-Content -Raw -LiteralPath 'apps/backend/src/test/resources/keycloak/oneqa-ci-realm.json'
        $template.Replace('${ONEQA_TEST_PASSWORD}', $env:ONEQA_TEST_PASSWORD) |
            Set-Content -LiteralPath "$import\oneqa-ci-realm.json" -Encoding utf8NoBOM
        $arguments = '/d /c bin\kc.bat start-dev --http-host=127.0.0.1 --http-port=18181 --import-realm'
        $identity = Start-Process -FilePath $env:ComSpec -ArgumentList $arguments -WorkingDirectory $kc `
            -NoNewWindow -PassThru -RedirectStandardOutput "$work\keycloak.log" -RedirectStandardError "$work\kc-error.log"
        $discovery = 'http://127.0.0.1:18181/realms/oneqa-ci/.well-known/openid-configuration'
        for ($i = 0; $i -lt 90 -and !$identity.HasExited; $i++) {
            try {
                $metadata = Invoke-RestMethod -Uri $discovery -TimeoutSec 3 -MaximumRedirection 0
                if ($metadata.issuer -eq 'http://127.0.0.1:18181/realms/oneqa-ci') {
                    $env:ONEQA_KEYCLOAK_TEST = 'true'
                    break
                }
            } catch { }
            Start-Sleep -Seconds 2
        }
        if ($identity.HasExited -or !$env:ONEQA_KEYCLOAK_TEST) {
            Get-Content -LiteralPath "$work\keycloak.log", "$work\kc-error.log" -Tail 20
            throw 'The test realm did not start.'
        }
    }
    Set-Location apps/backend
    mvn -B --no-transfer-progress verify
} finally {
    Pop-Location
    foreach ($entry in $previous.GetEnumerator()) {
        [Environment]::SetEnvironmentVariable($entry.Key, $entry.Value)
    }
    if ($identity -and !$identity.HasExited) {
        $identity.Kill($true)
        $identity.WaitForExit()
    }
    if ($started) { & "$PgBin\pg_ctl.exe" -D $database -w -m fast stop }
    Remove-Item -LiteralPath $work -Recurse -Force
}
