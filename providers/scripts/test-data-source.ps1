[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [ValidateSet('cassandra', 'clickhouse', 'cockroachdb')]
    [string]$Server
)

$ErrorActionPreference = 'Stop'
$root = Join-Path $PSScriptRoot '../..'
$suite = 'DataSourcePacketK3sIT'
switch ($Server) {
    'cassandra' {
        $methods = @('cassandraBuilderSharesSessionAndReadsNativeCqlPages', 'cassandraUnreachableContactPointReportsBuildFailure')
        $variables = @('CASSANDRA_HOST', 'CASSANDRA_PORT', 'CASSANDRA_DC')
    }
    'clickhouse' {
        $methods = @('clickHouseInsertsPagesAndRejectsJdbcTransactions')
        $variables = @('CLICKHOUSE_URL', 'CLICKHOUSE_USER', 'CLICKHOUSE_PASSWORD')
    }
    'cockroachdb' {
        $methods = @('cockroachBuilderCommitsRollsBackAndReturnsBothLeases')
        $variables = @('COCKROACH_URL', 'COCKROACH_USER')
    }
}
foreach ($suffix in $variables) {
    $name = "APPROOK_IT_$suffix"
    if ([string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($name))) {
        throw "Set $name for a dedicated disposable server."
    }
}

$report = Join-Path $root "providers/provider/target/surefire-reports/TEST-com.approok.provider.$suite.xml"
if (Test-Path -LiteralPath $report) { Remove-Item -LiteralPath $report }
$selector = $suite + '#' + ($methods -join '+')
& mvn -B -ntp -f (Join-Path $root 'pom.xml') -pl ':provider' -am "-Dtest=$selector" '-Dsurefire.failIfNoSpecifiedTests=false' test
if ($LASTEXITCODE -ne 0) { throw "$Server validation failed with Maven exit code $LASTEXITCODE" }
if (-not (Test-Path -LiteralPath $report)) { throw "Missing $suite report for $Server" }

$result = ([xml](Get-Content -LiteralPath $report -Raw)).testsuite
$actual = @($result.SelectNodes('testcase') | ForEach-Object { $_.name })
if ($result.name -ne "com.approok.provider.$suite" -or [int]$result.tests -ne $methods.Count -or
        [int]$result.skipped -ne 0 -or [int]$result.failures -ne 0 -or [int]$result.errors -ne 0 -or
        $actual.Count -ne $methods.Count -or $result.SelectSingleNode('testcase/skipped|testcase/failure|testcase/error') -or
        (Compare-Object -ReferenceObject $methods -DifferenceObject $actual -CaseSensitive)) {
    throw "Incomplete or unexpected $Server suite. Tests=$($result.tests), skipped=$($result.skipped), failures=$($result.failures), errors=$($result.errors)."
}
Write-Output "$Server passed $($result.tests) tests in $suite."
