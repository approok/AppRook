[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [ValidateSet('redis', 'valkey')]
    [string]$Server
)

$ErrorActionPreference = 'Stop'
$root = Join-Path $PSScriptRoot '../..'
$prefix = 'APPROOK_IT_' + $Server.ToUpperInvariant()
foreach ($suffix in 'PORT', 'PASSWORD') {
    $name = "${prefix}_$suffix"
    if ([string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($name))) {
        throw "Set $name for a dedicated authenticated server on loopback."
    }
}

$reports = @{
    'provider/target/surefire-reports/TEST-com.approok.provider.RedisValkeyIT.xml' = 9
    'provider-integration-tests/target/surefire-reports/TEST-com.approok.provider.integration.OptionalRedisDependencyTest.xml' = 2
}
foreach ($path in $reports.Keys) {
    $report = Join-Path $root "providers/$path"
    if (Test-Path -LiteralPath $report) { Remove-Item -LiteralPath $report }
}

# Upstream reactor modules have no matching tests. Require fresh reports in both test modules below.
$mavenArguments = @(
    '-B', '-ntp', '-f', (Join-Path $root 'pom.xml'), '-pl', ':provider-integration-tests', '-am',
    '-Dtest=RedisValkeyIT,OptionalRedisDependencyTest', '-Dsurefire.failIfNoSpecifiedTests=false',
    "-Dapprook.it.keyvalue=$Server", 'test'
)
& mvn @mavenArguments
if ($LASTEXITCODE -ne 0) { throw "$Server validation failed with Maven exit code $LASTEXITCODE" }

foreach ($path in $reports.Keys) {
    $report = Join-Path $root "providers/$path"
    if (-not (Test-Path -LiteralPath $report)) { throw "Missing $Server test report $path" }
    $suite = ([xml](Get-Content -LiteralPath $report -Raw)).testsuite
    if ([int]$suite.tests -lt $reports[$path] -or [int]$suite.skipped -ne 0 -or
            [int]$suite.failures -ne 0 -or [int]$suite.errors -ne 0) {
        throw "Incomplete $Server suite $path. Tests=$($suite.tests), skipped=$($suite.skipped), failures=$($suite.failures), errors=$($suite.errors)."
    }
    Write-Output "$Server $($suite.name) passed $($suite.tests) tests."
}
