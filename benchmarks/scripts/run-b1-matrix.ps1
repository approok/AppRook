[CmdletBinding()]
param(
    [Parameter(Mandatory)] [string] $Classpath,
    [Parameter(Mandatory)] [string] $OutputDirectory,
    [string] $Java = 'java',
    [switch] $IncludeLoopbackMesh
)

$ErrorActionPreference = 'Stop'
$javaPath = (Get-Command $Java -CommandType Application).Source
$javaVersion = (& $javaPath -version 2>&1) -join [Environment]::NewLine
if ($LASTEXITCODE -ne 0 -or $javaVersion -notmatch '(?m)^(openjdk|java) version "21(?:\.|")') {
    throw 'Java 21 is required.'
}
if (Test-Path -LiteralPath $OutputDirectory) {
    throw "Use a new output directory for each matrix: $OutputDirectory"
}
$outputRoot = (New-Item -ItemType Directory -Path $OutputDirectory).FullName
$workingDirectory = (Get-Location).ProviderPath
$javaOptions = @('-Xms32m', '-Xmx192m', '-XX:ActiveProcessorCount=2')
$driverOptions = @('--name=driver', '--worker-threads=2', '--timeout-ms=3000',
    '--payload-bytes=64', '--verify-echo', '--rate=20', '--inflight=8', '--warmup-s=1', '--duration-s=3')

function Start-Role($Processes, [string] $Directory, [string] $Role, [string[]] $Options) {
    $arguments = $javaOptions + @('-cp', $Classpath, 'com.approok.bench.Bench') + $Options
    $start = @{
        FilePath = $javaPath
        ArgumentList = ($arguments | ForEach-Object { '"' + $_ + '"' }) -join ' '
        WorkingDirectory = $workingDirectory
        PassThru = $true
        RedirectStandardOutput = Join-Path $Directory "$Role.stdout.log"
        RedirectStandardError = Join-Path $Directory "$Role.stderr.log"
    }
    if ($IsWindows) {
        $start.WindowStyle = 'Hidden'
    }
    $process = Start-Process @start
    $Processes.Add($process)
    [pscustomobject]@{ role = $Role; pid = $process.Id; java = $javaPath; arguments = $arguments } |
        ConvertTo-Json -Compress | Add-Content -LiteralPath (Join-Path $Directory 'commands.jsonl') -Encoding utf8
    return $process
}

function Wait-Ready([Diagnostics.Process] $Process, [string] $Log, [string] $Pattern) {
    $deadline = [DateTime]::UtcNow.AddSeconds(25)
    do {
        $match = Select-String -LiteralPath $Log -Pattern $Pattern | Select-Object -First 1
        if ($match) {
            return $match.Line
        }
        if ($Process.HasExited) {
            throw "Process $($Process.Id) exited before readiness. See $Log."
        }
        Start-Sleep -Milliseconds 100
    } while ([DateTime]::UtcNow -lt $deadline)
    throw "Timed out waiting for readiness in $Log."
}

function Get-LoopbackPort {
    $listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, 0)
    $listener.Start()
    try {
        return $listener.LocalEndpoint.Port
    } finally {
        $listener.Stop()
    }
}

function Measure-Case([string] $Topology, [int] $WorkerCount, [int] $Repeat) {
    $directory = (New-Item -ItemType Directory -Path (Join-Path $outputRoot "$Topology-$Repeat")).FullName
    $processes = [Collections.Generic.List[Diagnostics.Process]]::new()
    $resultDirectory = Join-Path $directory 'results'
    try {
        $expectedMembers = 1
        $driver = @('driver', 'b1', "--results=$resultDirectory") + $driverOptions
        if ($WorkerCount -eq 0) {
            $driver += '--route=local'
        } else {
            $expectedMembers = $WorkerCount + 2
            $port = Get-LoopbackPort
            $mesh = @('--host=127.0.0.1', '--cluster=bench-b1-matrix')
            $discoveryOptions = @('discovery', '--name=discovery', "--http-port=$port", '--worker-threads=2') + $mesh
            $discovery = Start-Role $processes $directory 'discovery' $discoveryOptions
            $ready = Wait-Ready $discovery (Join-Path $directory 'discovery.stdout.log') '^DISCOVERY READY http://127\.0\.0\.1:'
            $url = $ready.Substring('DISCOVERY READY '.Length).Trim()
            foreach ($worker in 1..$WorkerCount) {
                $name = "worker-$worker"
                $options = @('worker', "--name=$name", "--discovery=$url", '--worker-threads=2') + $mesh
                $process = Start-Role $processes $directory $name $options
                Wait-Ready $process (Join-Path $directory "$name.stdout.log") "^WORKER READY $name " | Out-Null
            }
            $driver += $mesh + @('--route=lookup', "--expect-workers=$WorkerCount", "--discovery=$url")
        }

        $process = Start-Role $processes $directory 'driver' $driver
        if (!$process.WaitForExit(45000) -or $process.ExitCode -ne 0) {
            throw "Driver failed or timed out. See $directory."
        }
        $files = @(Get-ChildItem -LiteralPath $resultDirectory -File -Filter 'b1-*.json')
        if ($files.Count -ne 1) {
            throw "Expected one raw result in $resultDirectory."
        }
        $result = Get-Content -Raw -LiteralPath $files[0].FullName | ConvertFrom-Json
        $metrics = $result.metrics
        $replyNodes = @($metrics.repliesPerNode.psobject.Properties).Count
        if ($result.clusterMembersAtStart -ne $expectedMembers -or
            ($WorkerCount -eq 0 -and $result.securityProfile -ne 'PRODUCTION') -or $result.params.'payload-bytes' -ne '64' -or
            !$metrics.verifyEcho -or $metrics.echoMismatches -ne 0 -or $metrics.failed -ne 0 -or
            $metrics.requestsSent -le 0 -or $metrics.responsesReceived -ne $metrics.requestsSent -or
            $metrics.responseFailures -ne 0 -or $metrics.droppedRequests -ne 0 -or
            $metrics.succeeded -le 0 -or $metrics.latency.count -ne $metrics.succeeded -or
            !$metrics.latency.histogramNanosBase64) {
            throw "Topology, echo or measurement validation failed. See $directory."
        }
        if ($WorkerCount -gt 0 -and $replyNodes -ne $WorkerCount) {
            throw "Expected replies from $WorkerCount remote workers. See $directory."
        }
        return [pscustomobject]@{
            topology = $Topology
            repeat = $Repeat
            succeeded = $metrics.succeeded
            replyNodes = $replyNodes
            latencySamples = $metrics.latency.count
            repliesPerSecond = $metrics.throughputPerSecond
            p50Us = $metrics.latency.p50
            p99Us = $metrics.latency.p99
            p999Us = $metrics.latency.p999
            rawResult = [IO.Path]::GetRelativePath($outputRoot, $files[0].FullName)
        }
    } finally {
        for ($index = $processes.Count - 1; $index -ge 0; $index--) {
            $process = $processes[$index]
            if (!$process.HasExited) {
                $process.Kill()
                $process.WaitForExit()
            }
            $process.Dispose()
        }
    }
}

$cases = [ordered]@{ local = 0 }
if ($IncludeLoopbackMesh) {
    $cases['remote-1'] = 1
    $cases['remote-2'] = 2
}
$runs = foreach ($repeat in 1..3) {
    foreach ($case in $cases.GetEnumerator()) {
        Measure-Case $case.Key $case.Value $repeat
    }
}
$medians = foreach ($topology in $cases.Keys) {
    $group = @($runs | Where-Object topology -eq $topology)
    [pscustomobject]@{
        topology = $topology
        repliesPerSecond = ($group.repliesPerSecond | Sort-Object)[1]
        p50Us = ($group.p50Us | Sort-Object)[1]
        p99Us = ($group.p99Us | Sort-Object)[1]
        p999Us = ($group.p999Us | Sort-Object)[1]
    }
}
$summary = [pscustomobject]@{ purpose = 'loopback harness verification'; runs = $runs; medians = @($medians) }
$summary | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath (Join-Path $outputRoot 'summary.json') -Encoding utf8
$summary.medians
