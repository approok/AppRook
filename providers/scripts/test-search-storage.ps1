[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [ValidateSet('elasticsearch', 'rustfs')]
    [string]$Server
)

$ErrorActionPreference = 'Stop'
$root = Join-Path $PSScriptRoot '../..'
$provider = 'provider/target/surefire-reports/TEST-com.approok.provider'
$consumer = 'provider-integration-tests/target/surefire-reports/TEST-com.approok.provider.integration'
if ($Server -eq 'elasticsearch') {
    $variables = @('ES_URL', 'ES_USER', 'ES_PASSWORD', 'ES_CA')
    $reports = @{
        "$provider.ElasticsearchLogSearchIT.xml" = 9
        "$consumer.OptionalElasticsearchDependencyTest.xml" = 1
    }
} else {
    $variables = @('RUSTFS_ENDPOINT', 'RUSTFS_ACCESS_KEY', 'RUSTFS_SECRET_KEY')
    $reports = @{
        "$provider.S3ObjectStorageIT.xml" = 7
        "$provider.s3.S3ShutdownTest.xml" = 4
        "$consumer.OptionalS3DependencyTest.xml" = 1
    }
}
foreach ($suffix in $variables) {
    $name = "APPROOK_IT_$suffix"
    if ([string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($name))) {
        throw "Set $name for the disposable $Server server."
    }
}

$tests = foreach ($path in $reports.Keys) {
    $report = Join-Path $root "providers/$path"
    if (Test-Path -LiteralPath $report) { Remove-Item -LiteralPath $report }
    [IO.Path]::GetFileNameWithoutExtension($path).Split('.')[-1]
}
$arguments = @(
    '-B', '-ntp', '-f', (Join-Path $root 'pom.xml'), '-pl', ':provider-integration-tests', '-am',
    "-Dtest=$($tests -join ',')", '-Dsurefire.failIfNoSpecifiedTests=false'
)
$trustStore = $null
$previousPassword = $env:APPROOK_IT_STORE_PASSWORD
try {
    if ($Server -eq 'elasticsearch') {
        if ($env:APPROOK_IT_ES_URL -notmatch '^https://127\.0\.0\.1:[0-9]+$') {
            throw 'Use HTTPS on numeric loopback for the disposable Elasticsearch node.'
        }
        $trustStore = Join-Path ([IO.Path]::GetTempPath()) "approok-es-$([guid]::NewGuid()).jks"
        $env:APPROOK_IT_STORE_PASSWORD = [guid]::NewGuid().ToString('N')
        & keytool -importcert -noprompt -storetype JKS -keystore $trustStore -storepass:env APPROOK_IT_STORE_PASSWORD -file $env:APPROOK_IT_ES_CA
        $env:APPROOK_IT_STORE_PASSWORD = $previousPassword
        if ($LASTEXITCODE) { throw 'Cannot import the Elasticsearch test certificate.' }
        # Only the forked test JVM trusts this certificate. Maven keeps its normal trust store.
        $arguments += "-DargLine=`"-Djavax.net.ssl.trustStore=$trustStore`""
    } else {
        $arguments += '-Dapprook.it.s3.backend=rustfs'
    }
    & mvn @arguments test
    if ($LASTEXITCODE) { throw "$Server validation failed with Maven exit code $LASTEXITCODE" }
} finally {
    if ($trustStore) {
        $env:APPROOK_IT_STORE_PASSWORD = $previousPassword
        if (Test-Path -LiteralPath $trustStore) { Remove-Item -LiteralPath $trustStore }
    }
}

foreach ($path in $reports.Keys) {
    $report = Join-Path $root "providers/$path"
    if (-not (Test-Path -LiteralPath $report)) { throw "Missing $Server test report $path" }
    $suite = ([xml](Get-Content -LiteralPath $report -Raw)).testsuite
    $expected = [IO.Path]::GetFileNameWithoutExtension($path).Substring('TEST-'.Length)
    if ($suite.name -ne $expected -or [int]$suite.tests -lt $reports[$path] -or
            $suite.SelectNodes('testcase').Count -ne [int]$suite.tests -or
            [int]$suite.failures -ne 0 -or [int]$suite.errors -ne 0 -or [int]$suite.skipped -ne 0 -or
            $suite.SelectSingleNode('testcase/skipped|testcase/failure|testcase/error')) {
        throw "Incomplete $Server test report $path"
    }
    Write-Output "$Server $($suite.name) passed $($suite.tests) tests."
}
