[CmdletBinding()]
param(
    [switch]$Offline,
    [string]$Settings,
    [switch]$Integration,
    [ValidateSet('docker', 'external')]
    [string]$DatabaseMode = 'docker',
    [ValidateSet('mariadb', 'mysql', 'postgresql', 'mssql', 'oracle', 'yugabytedb')]
    [string[]]$Database = @('mysql', 'postgresql', 'mssql', 'oracle', 'yugabytedb'),
    [switch]$AcceptMssqlLicense,
    [switch]$CompileIntegrationOnly
)

$ErrorActionPreference = 'Stop'
if (-not $Integration -and ($PSBoundParameters.ContainsKey('DatabaseMode') -or
        $PSBoundParameters.ContainsKey('Database') -or $AcceptMssqlLicense)) {
    throw 'Database options require -Integration.'
}
if ($Integration -and $CompileIntegrationOnly) { throw 'Choose -Integration or -CompileIntegrationOnly.' }

$rootPom = Join-Path $PSScriptRoot '../../pom.xml'
$module = if ($Integration -or $CompileIntegrationOnly) { ':provider-integration-tests' } else { ':provider' }
$mavenArguments = @('-B', '-ntp', '-f', $rootPom, '-pl', $module, '-am')
if ($Offline) { $mavenArguments += '-o' }
if ($Settings) { $mavenArguments += @('-s', (Resolve-Path -LiteralPath $Settings).Path) }
if ($Integration) {
    $classes = @{ mariadb = 'MariaDB'; mysql = 'MySQL'; postgresql = 'PostgreSQL'; mssql = 'MsSQL'; oracle = 'Oracle*'; yugabytedb = 'YugabyteDB' }
    $tests = ($Database | Select-Object -Unique | ForEach-Object { $classes[$_] + 'TransactionIT' }) -join ','
    $mavenArguments += @('-DskipITs=false', ('-Dit.test=' + $tests), ('-Dapprook.it.mode=' + $DatabaseMode),
        ('-Dapprook.it.acceptMssqlLicense=' + $AcceptMssqlLicense.ToString().ToLowerInvariant()))
    & mvn @mavenArguments verify
}
else { & mvn @mavenArguments test }
if ($LASTEXITCODE -ne 0) { throw "Provider validation failed with Maven exit code $LASTEXITCODE" }
