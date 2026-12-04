#Requires -Version 7.2
[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [string]$ZipkinJar,

    [string]$CollectorPath = 'otelcol',
    [string]$LokiPath = 'loki',
    [string]$PrometheusPath = 'prometheus'
)

$ErrorActionPreference = 'Stop'

function New-LoopbackPorts([string[]]$Names) {
    $listeners = [Collections.Generic.List[Net.Sockets.TcpListener]]::new()
    $ports = [ordered]@{}
    try {
        foreach ($name in $Names) {
            $listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, 0)
            $listeners.Add($listener)
            $listener.Start()
            $ports[$name] = $listener.LocalEndpoint.Port
        }
        return $ports
    } finally {
        foreach ($listener in $listeners) { $listener.Stop() }
    }
}

function Copy-Config([string]$Source, [string]$Destination, [System.Collections.IDictionary]$Replacements) {
    $config = Get-Content -LiteralPath $Source -Raw
    foreach ($entry in $Replacements.GetEnumerator()) {
        if (!$config.Contains($entry.Key)) { throw "Missing '$($entry.Key)' in $Source" }
        $config = $config.Replace($entry.Key, $entry.Value)
    }
    Set-Content -LiteralPath $Destination -Value $config
}

function Start-Backend([string]$Name, [string]$Executable, [string[]]$Options) {
    $optionsByName = @{
        FilePath = $Executable
        ArgumentList = $Options
        WorkingDirectory = $runDirectory
        PassThru = $true
        RedirectStandardOutput = Join-Path $runDirectory "$Name.stdout.log"
        RedirectStandardError = Join-Path $runDirectory "$Name.stderr.log"
    }
    if ($IsWindows) { $optionsByName.WindowStyle = 'Hidden' }
    $process = Start-Process @optionsByName
    $children.Add($process)
    return $process
}

function Stop-TestProcess([Diagnostics.Process]$Process) {
    if (!$Process.HasExited) { $Process.Kill() }
    if (!$Process.WaitForExit(5000)) { throw "Process $($Process.Id) did not exit" }
}

function Wait-Backend([string]$Name, [Diagnostics.Process]$Process, [string]$Url, [int]$ExpectedStatus = 200) {
    $deadline = [DateTime]::UtcNow.AddSeconds(45)
    $lastResult = 'No response'
    do {
        if ($Process.HasExited) { throw "$Name exited with code $($Process.ExitCode)" }
        try {
            $answer = Invoke-WebRequest $Url -NoProxy -TimeoutSec 2 -SkipHttpErrorCheck
            if ($answer.StatusCode -eq $ExpectedStatus) { return }
            $lastResult = "HTTP $($answer.StatusCode)"
        } catch {
            $lastResult = $_.Exception.Message
        }
        Start-Sleep -Milliseconds 250
    } while ([DateTime]::UtcNow -lt $deadline)
    throw "$Name did not become ready at $Url. Last result was $lastResult."
}

function Wait-InvoiceOutput([Diagnostics.Process]$Process, [string]$Marker) {
    $deadline = [DateTime]::UtcNow.AddSeconds(35)
    while ([DateTime]::UtcNow -lt $deadline) {
        $pending = $Process.StandardOutput.ReadLineAsync()
        $remaining = $deadline - [DateTime]::UtcNow
        if ($remaining -le [TimeSpan]::Zero) { break }
        $line = $pending.WaitAsync($remaining).GetAwaiter().GetResult()
        if ($null -eq $line) { throw "The invoice JVM exited before '$Marker'." }
        $invoiceOutput.Add($line)
        if ($line -eq $Marker) { return }
    }
    throw "The invoice JVM did not print '$Marker'."
}

function Read-Prometheus([string]$Url, [int]$ExpectedCount) {
    $upJobs = 'invoice-gateway', 'invoice-http', 'invoice-eventbus'
    $counts = [ordered]@{
        gatewayRequests = 'approok_http_requests_total{job="invoice-gateway",listener_kind="gateway"}'
        httpRequests = 'approok_http_requests_total{job="invoice-http",listener_kind="application"}'
        eventBusDeliveries = 'approok_eventbus_messages_received_total{job="invoice-eventbus",topic="invoices.import"}'
    }
    $queries = [ordered]@{}
    foreach ($job in $upJobs) { $queries[$job] = @{ expression = 'up{job="' + $job + '"}'; expected = 1 } }
    foreach ($counter in $counts.GetEnumerator()) {
        $queries[$counter.Key] = @{ expression = $counter.Value; expected = $ExpectedCount }
    }
    $deadline = [DateTime]::UtcNow.AddSeconds(25)
    do {
        $observed = [ordered]@{}
        $allMatched = $true
        foreach ($query in $queries.GetEnumerator()) {
            $uri = "$Url/api/v1/query?query=" + [Uri]::EscapeDataString($query.Value.expression)
            $answer = Invoke-RestMethod $uri -NoProxy -TimeoutSec 3
            $series = @($answer.data.result)
            $value = if ($answer.status -eq 'success' -and $series.Count -eq 1 -and $series[0].value.Count -eq 2) {
                [double]$series[0].value[1]
            }
            $observed[$query.Key] = $value
            if ($null -eq $value -or $value -ne $query.Value.expected) { $allMatched = $false }
        }
        if ($allMatched) { return $observed }
        Start-Sleep -Milliseconds 300
    } while ([DateTime]::UtcNow -lt $deadline)
    throw "Expected every invoice counter to be $ExpectedCount. Observed $($observed | ConvertTo-Json -Compress)."
}

function Read-Probes([System.Collections.IDictionary]$Targets) {
    $results = [ordered]@{}
    foreach ($target in $Targets.GetEnumerator()) {
        $statuses = [ordered]@{}
        foreach ($probe in 'livez', 'readyz') {
            $response = Invoke-WebRequest "$($target.Value)/$probe" -NoProxy -TimeoutSec 3 -SkipHttpErrorCheck
            if ($response.StatusCode -ne 200 -or ($response.Content | ConvertFrom-Json).status -ne 'UP') {
                throw "$($target.Key) /$probe returned HTTP $($response.StatusCode). Body was $($response.Content)."
            }
            $statuses[$probe] = $response.StatusCode
        }
        $results[$target.Key] = $statuses
    }
    return $results
}

function Wait-TraceAndLog([string]$ZipkinUrl, [string]$LokiUrl, [string]$TraceId, [string]$SpanId, [string]$Since) {
    $query = '{service_name="invoice-eventbus"} | trace_id="' + $TraceId + '" | approok_event_name="invoice.import.started"'
    $logUrl = "$LokiUrl/loki/api/v1/query_range?start=$Since&query=" + [Uri]::EscapeDataString($query)
    $deadline = [DateTime]::UtcNow.AddSeconds(25)
    do {
        $response = Invoke-WebRequest "$ZipkinUrl/api/v2/trace/$TraceId" -NoProxy -TimeoutSec 3 -SkipHttpErrorCheck
        $spans = @()
        if ($response.StatusCode -eq 200) { $spans = @($response.Content | ConvertFrom-Json) }
        $streams = @((Invoke-RestMethod $logUrl -NoProxy -TimeoutSec 3).data.result)
        if ($spans.Count -ge 3 -and $streams.Count -gt 0) { break }
        Start-Sleep -Milliseconds 300
    } while ([DateTime]::UtcNow -lt $deadline)

    $gateway = @($spans | Where-Object { $_.localEndpoint.serviceName -eq 'invoice-gateway' -and $_.name -eq 'gateway GET' })
    $http = @($spans | Where-Object { $_.localEndpoint.serviceName -eq 'invoice-http' -and $_.name -eq 'GET' })
    $worker = @($spans | Where-Object { $_.localEndpoint.serviceName -eq 'invoice-eventbus' -and $_.name -eq 'eventbus receive' })
    if ($gateway.Count -ne 1 -or $http.Count -ne 1 -or $worker.Count -ne 1 -or
            $http[0].parentId -ne $gateway[0].id -or $worker[0].parentId -ne $http[0].id -or
            $worker[0].id -ne $SpanId -or @($spans | Where-Object traceId -NE $TraceId).Count -ne 0) {
        throw "Zipkin did not show Gateway → HTTP → EventBus for trace $TraceId. Observed $($spans | ConvertTo-Json -Depth 10 -Compress)."
    }
    if ($streams.Count -ne 1 -or $streams[0].values.Count -ne 1 -or
            $streams[0].stream.trace_id -ne $TraceId -or $streams[0].stream.span_id -ne $SpanId -or
            $streams[0].values[0][1] -ne 'Started the invoice import') {
        throw "Loki did not show the invoice EventBus log for $TraceId/$SpanId. Observed $($streams | ConvertTo-Json -Depth 10 -Compress)."
    }
    return @{ spans = $spans; logs = $streams }
}

function Resolve-Program([string]$Name) {
    return Get-Command $Name -CommandType Application | Select-Object -First 1 -ExpandProperty Source
}

$repo = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../..')).Path
$java = Resolve-Program java
$maven = Resolve-Program mvn
$collector = Resolve-Program $CollectorPath
$loki = Resolve-Program $LokiPath
$prometheus = Resolve-Program $PrometheusPath
if (!(Test-Path -LiteralPath $ZipkinJar -PathType Leaf)) { throw "Zipkin JAR not found at $ZipkinJar" }
$zipkin = (Resolve-Path -LiteralPath $ZipkinJar).Path

$runDirectory = Join-Path $repo ('approok-examples/target/invoice-observability/' + [Guid]::NewGuid().ToString('N'))
[void][IO.Directory]::CreateDirectory($runDirectory)
Write-Host "Invoice observability artifacts at $runDirectory"
$dependencyDirectory = Join-Path $runDirectory 'deps'
$buildLog = Join-Path $runDirectory 'maven.log'
Write-Host 'Building the invoice example...'
& $maven -B -ntp -f (Join-Path $repo 'pom.xml') -pl approok-examples -am '-Dmaven.test.skip=true' "-DoutputDirectory=$dependencyDirectory" package *> $buildLog
if ($LASTEXITCODE -ne 0) { throw "Maven failed. See $buildLog" }

$resourceDirectory = Join-Path $repo 'approok-examples/src/main/resources/examples'
$observabilityDirectory = Join-Path $resourceDirectory 'observability'
$ports = New-LoopbackPorts @('otlp', 'zipkin', 'loki', 'lokiGrpc', 'prometheus',
    'gatewayMetrics', 'httpMetrics', 'workerMetrics', 'httpHealth', 'workerHealth')
$zipkinUrl = "http://127.0.0.1:$($ports.zipkin)"
$lokiUrl = "http://127.0.0.1:$($ports.loki)"
$collectorUrl = "http://127.0.0.1:$($ports.otlp)"
$prometheusUrl = "http://127.0.0.1:$($ports.prometheus)"
$probeTargets = [ordered]@{
    httpService = "http://127.0.0.1:$($ports.httpHealth)"
    eventBusWorker = "http://127.0.0.1:$($ports.workerHealth)"
}

$profile = Get-Content -LiteralPath (Join-Path $observabilityDirectory 'invoice-observability.json') -Raw | ConvertFrom-Json
$profile.tracingConfig.endpoint = "$collectorUrl/v1/traces"
$profile.loggerConfig.otlp.endpoint = "$collectorUrl/v1/logs"
$profile.httpService.healthConfig.port = $ports.httpHealth
$profile.worker.healthConfig.port = $ports.workerHealth
$metricsNodes = [ordered]@{ gateway = $ports.gatewayMetrics; httpService = $ports.httpMetrics; worker = $ports.workerMetrics }
$scrapeReplacements = [ordered]@{}
foreach ($node in $metricsNodes.GetEnumerator()) {
    $settings = $profile.($node.Key).metricsConfig
    $scrapeReplacements["127.0.0.1:$($settings.port)"] = "127.0.0.1:$($node.Value)"
    $settings.port = $node.Value
}
$profilePath = Join-Path $runDirectory 'invoice-observability.json'
$profile | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath $profilePath

$collectorConfig = Join-Path $runDirectory 'otel-tracing.yaml'
Copy-Config (Join-Path $observabilityDirectory 'otel-tracing.yaml') $collectorConfig ([ordered]@{
    '127.0.0.1:4318' = "127.0.0.1:$($ports.otlp)"
    '127.0.0.1:3100' = "127.0.0.1:$($ports.loki)"
    '127.0.0.1:9411' = "127.0.0.1:$($ports.zipkin)"
})
$prometheusConfig = Join-Path $runDirectory 'invoice-observability-prometheus.yaml'
Copy-Config (Join-Path $observabilityDirectory 'invoice-observability-prometheus.yaml') $prometheusConfig $scrapeReplacements
$lokiConfig = Join-Path $resourceDirectory 'log/loki-local.yaml'

$children = [Collections.Generic.List[Diagnostics.Process]]::new()
$invoiceOutput = [Collections.Generic.List[string]]::new()
$invoiceError = $null
$remainingInvoiceOutput = $null
try {
    Write-Host 'Starting Loki, Zipkin, Collector and Prometheus...'
    $lokiProcess = Start-Backend 'loki' $loki @(
        ('-config.file="' + $lokiConfig + '"')
        "-server.http-listen-port=$($ports.loki)"
        "-server.grpc-listen-port=$($ports.lokiGrpc)"
    )
    $zipkinProcess = Start-Backend 'zipkin' $java @(
        '-jar'
        ('"' + $zipkin + '"')
        '--armeria.ports[0].address=127.0.0.1'
        "--armeria.ports[0].port=$($ports.zipkin)"
        '--zipkin.storage.type=mem'
    )
    $collectorProcess = Start-Backend 'collector' $collector @(('--config="' + $collectorConfig + '"'))
    $prometheusProcess = Start-Backend 'prometheus' $prometheus @(
        ('--config.file="' + $prometheusConfig + '"')
        "--web.listen-address=127.0.0.1:$($ports.prometheus)"
        '--storage.tsdb.path=prometheus-data'
    )
    Wait-Backend 'Zipkin' $zipkinProcess "$zipkinUrl/health"
    Wait-Backend 'Loki' $lokiProcess "$lokiUrl/ready"
    Wait-Backend 'Collector' $collectorProcess "$collectorUrl/" 404
    Wait-Backend 'Prometheus' $prometheusProcess "$prometheusUrl/-/ready"
    $since = ([DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds() * 1000000L).ToString([Globalization.CultureInfo]::InvariantCulture)

    $classpath = (Join-Path $repo 'approok-examples/target/classes') + [IO.Path]::PathSeparator + (Join-Path $dependencyDirectory '*')
    $start = [Diagnostics.ProcessStartInfo]::new($java)
    $start.WorkingDirectory = $repo
    $start.CreateNoWindow = $true
    $start.UseShellExecute = $false
    $start.RedirectStandardInput = $true
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    foreach ($argument in @('-cp', $classpath, 'com.approok.examples.gateway.InvoiceTracingExample', '-c', '--f', $profilePath)) {
        $start.ArgumentList.Add($argument)
    }
    $invoiceProcess = [Diagnostics.Process]::Start($start)
    $children.Add($invoiceProcess)
    $invoiceError = $invoiceProcess.StandardError.ReadToEndAsync()
    Wait-InvoiceOutput $invoiceProcess 'Press Enter to submit one invoice.'
    $before = Read-Prometheus $prometheusUrl 0
    $healthBefore = Read-Probes $probeTargets

    Write-Host 'Submitting one invoice...'
    $invoiceProcess.StandardInput.WriteLine()
    $invoiceProcess.StandardInput.Flush()
    Wait-InvoiceOutput $invoiceProcess 'Press Enter to stop the example.'
    $remainingInvoiceOutput = $invoiceProcess.StandardOutput.ReadToEndAsync()
    $transcript = $invoiceOutput -join [Environment]::NewLine
    $traceId = [regex]::Match($transcript, '(?m)^APPROOK_TRACE_ID=([0-9a-f]{32})').Groups[1].Value
    $spanId = [regex]::Match($transcript, '(?m)^APPROOK_LOG_SPAN_ID=([0-9a-f]{16})').Groups[1].Value
    if (!$traceId -or !$spanId -or $transcript -notmatch 'Gateway HTTP 200' -or
            $transcript -notmatch 'accepted=1, dropped=0') {
        throw 'The invoice example did not confirm an HTTP 200, one exported log and a correlated span.'
    }
    $after = Read-Prometheus $prometheusUrl 1
    $healthAfter = Read-Probes $probeTargets
    $correlation = Wait-TraceAndLog $zipkinUrl $lokiUrl $traceId $spanId $since

    Write-Host 'Stopping Collector and checking liveness and readiness again...'
    Stop-TestProcess $collectorProcess
    $healthWithoutCollector = Read-Probes $probeTargets

    $invoiceProcess.StandardInput.WriteLine()
    $invoiceProcess.StandardInput.Flush()
    if (!$invoiceProcess.WaitForExit(20000) -or $invoiceProcess.ExitCode -ne 0) {
        throw 'The invoice JVM did not shut down successfully.'
    }
    $verification = [ordered]@{
        traceId = $traceId
        eventBusSpanId = $spanId
        gatewayHttpStatus = 200
        ports = $ports
        prometheusBefore = $before
        prometheusAfter = $after
        zipkinSpans = $correlation.spans
        lokiLogs = $correlation.logs
        healthBefore = $healthBefore
        healthAfter = $healthAfter
        healthWithoutCollector = $healthWithoutCollector
    }
} finally {
    $cleanupErrors = [Collections.Generic.List[string]]::new()
    for ($i = $children.Count - 1; $i -ge 0; $i--) {
        $process = $children[$i]
        try {
            Stop-TestProcess $process
        } catch {
            $cleanupErrors.Add($_.Exception.Message)
        } finally {
            $process.Dispose()
        }
    }
    if ($null -ne $remainingInvoiceOutput -and $remainingInvoiceOutput.IsCompletedSuccessfully) {
        $invoiceOutput.Add($remainingInvoiceOutput.Result)
    }
    $invoiceOutput | Set-Content -LiteralPath (Join-Path $runDirectory 'invoice.stdout.log')
    if ($null -ne $invoiceError -and $invoiceError.IsCompletedSuccessfully) {
        $invoiceError.Result | Set-Content -LiteralPath (Join-Path $runDirectory 'invoice.stderr.log')
    }
    if ($cleanupErrors.Count -gt 0) { throw ($cleanupErrors -join [Environment]::NewLine) }
}

$verificationPath = Join-Path $runDirectory 'verification.json'
$verification | ConvertTo-Json -Depth 20 | Set-Content -LiteralPath $verificationPath
Write-Host "Invoice observability passed. Trace $traceId. Results at $verificationPath"
