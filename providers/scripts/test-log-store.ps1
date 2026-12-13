[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [ValidateSet('mongodb', 'couchbase')]
    [string]$Server
)

$ErrorActionPreference = 'Stop'
$root = Join-Path $PSScriptRoot '../..'
if ($Server -eq 'mongodb') {
    $test = 'MongoDbLogStoreIT'
    $minimum = 17
    $settings = @('PORT', 'USER', 'PASSWORD')
} else {
    $test = 'CouchBaseLogStoreIT'
    $minimum = 15
    $settings = @('MANAGER_PORT', 'KV_PORT', 'QUERY_PORT', 'USER', 'PASSWORD')
}
foreach ($suffix in $settings) {
    $name = 'APPROOK_IT_' + $Server.ToUpperInvariant() + '_' + $suffix
    if ([string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($name))) {
        throw "Set $name for a dedicated authenticated server on loopback."
    }
}

$report = Join-Path $root "approok-log/target/surefire-reports/TEST-com.approok.log.$test.xml"
if (Test-Path -LiteralPath $report) { Remove-Item -LiteralPath $report }
& mvn -B -ntp -f (Join-Path $root 'pom.xml') -pl ':approok-log' -am "-Dtest=$test" '-Dsurefire.failIfNoSpecifiedTests=false' test
if ($LASTEXITCODE -ne 0) { throw "$Server validation failed with Maven exit code $LASTEXITCODE" }
if (-not (Test-Path -LiteralPath $report)) { throw "Missing $test report" }
$suite = ([xml](Get-Content -LiteralPath $report -Raw)).testsuite
if ([int]$suite.tests -lt $minimum -or [int]$suite.skipped -ne 0 -or
        [int]$suite.failures -ne 0 -or [int]$suite.errors -ne 0) {
    throw "Incomplete $test suite. Tests=$($suite.tests), skipped=$($suite.skipped), failures=$($suite.failures), errors=$($suite.errors)."
}
Write-Output "$test passed $($suite.tests) tests."
