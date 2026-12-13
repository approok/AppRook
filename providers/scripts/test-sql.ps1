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
    [switch]$RequireAllIntegrationTests,
    [switch]$CompileIntegrationOnly
)

$ErrorActionPreference = 'Stop'
if (-not $Integration -and ($PSBoundParameters.ContainsKey('DatabaseMode') -or
        $PSBoundParameters.ContainsKey('Database') -or $AcceptMssqlLicense -or $RequireAllIntegrationTests)) {
    throw 'Database options require -Integration.'
}
if ($Integration -and $CompileIntegrationOnly) { throw 'Choose -Integration or -CompileIntegrationOnly.' }

$rootPom = Join-Path $PSScriptRoot '../../pom.xml'
$module = if ($Integration -or $CompileIntegrationOnly) { ':provider-integration-tests' } else { ':provider' }
$mavenArguments = @('-B', '-ntp', '-f', $rootPom, '-pl', $module, '-am')
if ($Offline) { $mavenArguments += '-o' }
if ($Settings) { $mavenArguments += @('-s', (Resolve-Path -LiteralPath $Settings).Path) }
if ($Integration) {
    $classes = @{
        mariadb = 'MariaDBTransactionIT'
        mysql = 'MySQLTransactionIT'
        postgresql = 'PostgreSQLTransactionIT'
        mssql = 'MsSQLTransactionIT'
        oracle = @('OracleTransactionIT', 'OraclePooledTransactionIT')
        yugabytedb = 'YugabyteDBTransactionIT'
    }
    $tests = @($Database | Select-Object -Unique | ForEach-Object { $classes[$_] })
    if ($tests.Count -eq 0) { throw 'Select at least one database for integration tests.' }
    $mavenArguments += @('-DskipITs=false', ('-Dit.test=' + ($tests -join ',')), ('-Dapprook.it.mode=' + $DatabaseMode),
        ('-Dapprook.it.acceptMssqlLicense=' + $AcceptMssqlLicense.ToString().ToLowerInvariant()))

    if ($RequireAllIntegrationTests) {
        $reports = foreach ($testClass in $tests) {
            Join-Path $PSScriptRoot "../provider-integration-tests/target/failsafe-reports/TEST-com.approok.provider.integration.$testClass.xml"
        }
        foreach ($report in $reports) {
            if (Test-Path -LiteralPath $report) { Remove-Item -LiteralPath $report }
        }
    }
    & mvn @mavenArguments verify
}
else { & mvn @mavenArguments test }
if ($LASTEXITCODE -ne 0) { throw "Provider validation failed with Maven exit code $LASTEXITCODE" }

if ($RequireAllIntegrationTests) {
    foreach ($report in $reports) {
        if (-not (Test-Path -LiteralPath $report)) { throw "Missing live SQL report $report" }
        [xml]$result = Get-Content -LiteralPath $report -Raw
        $suite = $result.testsuite
        if ([int]$suite.tests -lt 1 -or [int]$suite.skipped -ne 0 -or
                [int]$suite.failures -ne 0 -or [int]$suite.errors -ne 0) {
            throw "Expected every test in $($suite.name) to pass. Tests=$($suite.tests), skipped=$($suite.skipped), failures=$($suite.failures), errors=$($suite.errors)."
        }
    }
}
