# Initialize a fresh single-node Couchbase test container on loopback.
$ErrorActionPreference = 'Stop'
foreach ($suffix in 'MANAGER_PORT', 'QUERY_PORT', 'KV_PORT', 'USER', 'PASSWORD') {
    $name = "APPROOK_IT_COUCHBASE_$suffix"
    if ([string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($name))) {
        throw "Set $name for a fresh disposable Couchbase container."
    }
}
$manager = "http://127.0.0.1:$env:APPROOK_IT_COUCHBASE_MANAGER_PORT"
$query = "http://127.0.0.1:$env:APPROOK_IT_COUCHBASE_QUERY_PORT/query/service"
$bucket = 'approok-logs-it'
$user = $env:APPROOK_IT_COUCHBASE_USER
$password = $env:APPROOK_IT_COUCHBASE_PASSWORD

function Wait-ForCouchbase([string]$Operation, [scriptblock]$Probe) {
    for ($i = 0; $i -lt 60; $i++) {
        try {
            if (& $Probe) { return }
        } catch [System.Net.Http.HttpRequestException], [System.Threading.Tasks.TaskCanceledException] {
            # The port can open before the requested service is available.
        }
        Start-Sleep -Seconds 1
    }
    throw "Timed out waiting for $Operation"
}

Wait-ForCouchbase 'management' {
    (Invoke-RestMethod "$manager/pools" -TimeoutSec 3).implementationVersion
}
if ((Invoke-RestMethod "$manager/pools").pools.Count -ne 0) {
    throw 'Use an uninitialized disposable Couchbase container.'
}
$settings = @{
    port = 8091
    username = $user
    password = $password
    services = 'kv,index,n1ql'
    memoryQuota = 512
    indexMemoryQuota = 256
    indexerStorageMode = 'forestdb'
}
Invoke-RestMethod "$manager/clusterInit" -Method Post -Body $settings | Out-Null
$authorization = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes("$user" + ':' + $password))
$headers = @{Authorization = "Basic $authorization"}
Wait-ForCouchbase 'a healthy Couchbase node' {
    (Invoke-RestMethod "$manager/pools/default" -Headers $headers -TimeoutSec 3).nodes[0].status -eq 'healthy'
}
$ports = @{
    hostname = '127.0.0.1'
    kv = $env:APPROOK_IT_COUCHBASE_KV_PORT
    mgmt = $env:APPROOK_IT_COUCHBASE_MANAGER_PORT
    n1ql = $env:APPROOK_IT_COUCHBASE_QUERY_PORT
}
Invoke-RestMethod "$manager/node/controller/setupAlternateAddresses/external" -Method Put -ContentType 'application/x-www-form-urlencoded' -Headers $headers -Body $ports | Out-Null
$bucketSettings = @{name = $bucket; bucketType = 'couchbase'; ramQuotaMB = 128; replicaNumber = 0}
Invoke-RestMethod "$manager/pools/default/buckets" -Method Post -Headers $headers -Body $bucketSettings | Out-Null
Wait-ForCouchbase 'the test bucket' {
    (Invoke-RestMethod "$manager/pools/default/buckets/$bucket" -Headers $headers -TimeoutSec 3).nodes[0].status -eq 'healthy'
}
Wait-ForCouchbase 'the primary index' {
    $body = @{statement = 'CREATE PRIMARY INDEX IF NOT EXISTS ON ' + [char]96 + $bucket + [char]96}
    (Invoke-RestMethod $query -Method Post -Headers $headers -Body $body -TimeoutSec 15).status -eq 'success'
}
Wait-ForCouchbase 'the indexed query' {
    $body = @{statement = 'SELECT RAW COUNT(*) FROM ' + [char]96 + $bucket + [char]96 + ' WHERE trackingId IS NOT NULL'}
    (Invoke-RestMethod $query -Method Post -Headers $headers -Body $body -TimeoutSec 5).status -eq 'success'
}
