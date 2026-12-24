# AppRook benchmarks

Reproducible benchmarks for EventBus request/reply in one JVM and over the TCP mesh (B1), and method-level scaling of a data-heavy job (B3). Each driver run writes its parameters, environment, AppRook commit and latency histogram to JSON.

The module is not part of the root reactor, so a normal `mvn package` at the repository root does not build it.

## Rules for publishable numbers

- Scenario code, scripts and settings live in this directory. A published number names the commit it ran on.
- Hardware, network, JVM flags and AppRook settings are published with the result.
- Competitors run on the same machines with documented, reasonable settings. If a competitor's maintainers point out a better setting, rerun and publish both.
- Report the median of at least three runs plus p99 and p99.9 latency. Never report only the best run.
- For distributed measurements, put load generators on separate machines from the workers.
- `scripts/run-local.sh` runs everything on one machine. Use it to check the harness, not to produce numbers.

## Build

```sh
mvn -pl approok-web -am install -DskipTests
mvn -f benchmarks/pom.xml package
```

The classpath for every command below is `benchmarks/target/approok-benchmarks.jar:benchmarks/target/dependency/*` (use `;` on Windows). Set `APPROOK_BENCH_COMMIT=$(git rev-parse --short HEAD)` so result files record the commit.

## Roles

The `driver` and `worker` commands use HTTP discovery for remote runs. The `b1-pair` command uses TCP Discovery on two loopback participants. Both paths exchange EventBus requests over persistent TCP connections. A local B1 driver hosts the echo consumer in the same application.

| Command | What it does |
| --- | --- |
| `check-b1-pair <file>` | Checks the public inputs for the offline, exactly two-member B1 latency case. Opens no sockets. |
| `b1-pair worker <file>` | Starts the Production loopback worker with TCP Discovery and one exclusive echo consumer. |
| `b1-pair driver <file> [results-directory]` | Verifies the worker on both TLS channels and runs B1 with lookup routing. Defaults to `results/local`. |
| `discovery --host=<ip> --http-port=18080` | Runs the discovery server. One per cluster. Prints the URL to pass as `--discovery`. |
| `worker --discovery=<url> --host=<ip>` | Serves the B1 echo method. With `--data=<dir> --parallel=N` it also serves the B3 mizan method on N threads. |
| `driver b1 --discovery=<url> --host=<ip> --expect-workers=N ...` | Generates B1 load and writes `results/b1-*.json`. |
| `driver b1 --route=local ...` | Runs the B1 driver and echo consumer in the same JVM. |
| `driver b3 --discovery=<url> --host=<ip> --expect-workers=N --data=<dir>` | Runs one B3 job and writes `results/b3-*.json`. |
| `mizan-gen --data=<dir> ...` | Writes the synthetic e-Defter data set. |
| `mizan-reference --data=<dir>` | Runs the same mizan method serially in one process. |
| `mizan-checksum --csv=<file>` | Checksums a result produced elsewhere, for example by PostgreSQL. |
| `merge <b1-result.json> ...` | Combines the results of parallel B1 drivers into one throughput and latency figure. |

`--host` is the address other members use to reach this process. Thread counts default to the number of CPUs and can be set with `--context-threads` and `--worker-threads`.

## B1: EventBus request/reply

### Check a two-member configuration offline

From the repository root, use Java 21 to check the [synthetic loopback example](b1-pair.example.properties) without compiling the reactor. The same check is available as `com.approok.bench.Bench check-b1-pair benchmarks/b1-pair.example.properties` on the benchmark classpath.

```sh
java --source 21 benchmarks/src/main/java/com/approok/bench/B1Pair.java benchmarks/b1-pair.example.properties
```

The file contains one literal `key=value` per line. Blank lines and full-line `#` comments are allowed. Both roles share a cluster UUID and use distinct member UUIDs and four distinct loopback ports. The check fixes Production, TCP Discovery, mutual TLS on both transports, lookup routing, verified echo and a single outstanding request. Use only public synthetic values. The check does not open listeners, load certificates, verify port availability or start either member.

The existing HTTP worker mode still requires a separate discovery member. See [EventBus measurements](acceptance.md) for the two-member launch requirements and evidence.

### Run the two-member loopback check

For a short functional check, use a JDK 21 installation with `keytool` and the local build dependencies described above.

```sh
mvn -o -f benchmarks/pom.xml -Dtest=B1PairLoopbackIT test
```

This opt-in test starts two JVMs with distinct temporary test identities, four available IPv4 loopback ports and peer-specific trust stores. It runs a 1 s warmup and a 2 s sample. Set `APPROOK_BENCH_COMMIT` to the full base revision or pass it to the test as `-Dapprook.bench.commit=<full-revision>`. The test removes the temporary TLS files and saves the verified JSON result and a separate build checksum file under `benchmarks/target/b1-pair-loopback/`. Use it to check routing and authentication. A distributed performance comparison requires separate machines.

For a manual rehearsal, use the same public pair file in two terminals. Set `APPROOK_B1_TLS_DIR` separately for each process to a private directory containing `identity.jks`, `trust.jks`, `identity.password` and `trust.password`. Each password file holds one line. The identity store needs a single private key with the store password and a certificate for both client and server authentication. Include the role's [member URI and loopback IP SANs](acceptance.md#two-member-loopback-inputs). The trust store must contain trusted certificate entries only. Keep the directories outside the source and results trees. Missing or invalid inputs stop the command before deployment.

Use the benchmark classpath from [Build](#build). Start the worker first and wait for `B1 PAIR LISTENING worker Production` before starting the driver.

```sh
java -cp "$CP" com.approok.bench.Bench b1-pair worker benchmarks/b1-pair.example.properties
java -cp "$CP" com.approok.bench.Bench b1-pair driver benchmarks/b1-pair.example.properties results/local
```

The worker exits after the driver leaves. Retain both process logs with the driver's JSON, including any topology events. The driver rejects membership changes, unexpected responders and echo failures.

### Driver options

Each worker registers an echo consumer. The closed-loop driver keeps up to `--inflight` requests outstanding; inline local replies complete before the local sender issues its next request. With `--rate=<req/s>` the driver sends on a fixed schedule and measures latency from the intended send time, so queueing delay is counted.
The success count and latency histogram include the successful replies completed in the same measurement window.
The driver also records requests sent, responses received, response failures and dropped requests across warmup, sampling and draining. The matrix requires every sent request to finish successfully, with no dropped requests. A drain timeout fails the driver.
Each B1 result records the driver's effective deployment security profile.

| Option | Default | Meaning |
| --- | --- | --- |
| `--payload-bytes` | 256 | Request size. The reply has the same size unless the worker sets `--reply-bytes`. |
| `--inflight` | 64 | Outstanding requests per driver. |
| `--rate` | 0 | Requests per second for open-loop runs. 0 means closed loop. |
| `--warmup-s` / `--duration-s` | 10 / 30 | Warmup is discarded. |
| `--route` | `lookup` | `local` hosts the consumer in the driver JVM. `lookup` chooses a remote consumer per request. `direct` resolves remote consumers once and uses them round robin. |
| `--verify-echo` | `false` | Compares the probe and each successful reply with the request bytes. A probe mismatch stops the driver. Load mismatches count as failures and are included in `echoMismatches`. Use the workers' default echo bodies for this check. |

One driver cannot load a large cluster. Start one driver per load machine with the same settings, then run `merge` on their result files.

Planned sweeps: workers 3, 10, 50 and 100+; payload 64 B, 1 KiB and 16 KiB; inflight 1 (pure latency) up to saturation; open-loop at 50%, 80% and 95% of the closed-loop maximum; TLS off and on.

Comparisons: Vert.x clustered EventBus (Hazelcast cluster manager) for the same request/reply pattern, and RabbitMQ RPC with direct reply-to.

## B3: method-level scaling with a synthetic mizan

A trial balance (mizan) sums debits and credits per account for each customer's ledger, at three account levels (`120`, `120.01`, `120.01.0042`). The data set is synthetic but shaped like e-Defter data: balanced journal entries of two to four lines, accounts from the Turkish uniform chart of accounts with a skewed usage pattern, and optionally a Pareto distribution of ledger sizes so a few customers are very large.

```sh
java -cp "$CP" com.approok.bench.Bench mizan-gen --data=/shared/mizan \
     --customers=400 --rows-per-customer=2000000 --chunk-rows=100000 --size-dist=pareto
```

The data directory must be visible to every worker (NFS or similar) at the path passed as `--data`. The driver sends one request per chunk to the method `bench.b3.mizan.chunk`, merges partial sums and rolls them up. Each run checks that the row count matches the manifest and that every customer balances, and prints the SHA-256 of the sorted result. The checksum must equal the one from `mizan-reference` and from the PostgreSQL baseline.

Planned sweeps: total rows from 10^8 to 10^10; workers 1, 2, 4, 8, 16, 32, 64 and up; `--parallel` 1 to the number of cores. The headline is the scaling curve (rows/s against total consumer threads) and the time to finish a fixed month-end data set.

### PostgreSQL baseline

```sh
PGURL=postgresql://user@db-host:5432/bench benchmarks/baseline/postgres/run.sh /shared/mizan 3
```

The script loads the same CSV chunks into one table, runs `baseline/postgres/mizan.sql` three times and checksums the output with the same code as the AppRook driver. Load time and query time are reported separately, because AppRook reads the files on each run while PostgreSQL loads them once. Record `max_parallel_workers_per_gather`, `work_mem` and `shared_buffers`; the script stores them in its result file.

## Local smoke test

With PowerShell 7 and Java 21, the B1 matrix runs a 64-byte echo in one JVM under the Production profile. It runs three repetitions at 20 requests/s and reports medians for throughput and latency. Raw JSON, histograms, role commands and logs stay in the requested output directory. Use this short matrix to verify the harness. The optional `-IncludeLoopbackMesh` switch also exercises the existing HTTP discovery smoke topologies with one or two workers on 127.0.0.1. A separate two-member authenticated TCP Discovery and Node TCP measurement needs the supported secure launch configuration and must be validated with the selected AppRook build.

```powershell
$jar = (Resolve-Path -LiteralPath benchmarks/target/approok-benchmarks.jar).Path
$dependencies = (Resolve-Path benchmarks/target/dependency).Path
$cp = $jar + [IO.Path]::PathSeparator + (Join-Path $dependencies '*')
$env:APPROOK_BENCH_COMMIT = git rev-parse HEAD
$env:APPROOK_SECURITY_PROFILE = 'Production'
$output = Join-Path ([IO.Path]::GetTempPath()) ('approok-b1-' + [guid]::NewGuid().ToString('N'))
pwsh -File benchmarks/scripts/run-b1-matrix.ps1 -Classpath $cp -OutputDirectory $output
```

```sh
benchmarks/scripts/run-local.sh b1 2 --warmup-s=3 --duration-s=10
java -cp "$CP" com.approok.bench.Bench mizan-gen --data=benchmarks/target/mizan-data --customers=12 --rows-per-customer=250000 --chunk-rows=25000 --size-dist=pareto
benchmarks/scripts/run-local.sh b3 2
```

Logs go to `benchmarks/target/local-logs/` and results to `benchmarks/results/local/`.

## Not yet in this harness

- B2 cache query latency at 10M and 100M+ records against Hazelcast and Apache Ignite.
- B4 Stream chain fan-out against a shared folder or S3 with polling.
- B5 rolling upgrade under load.
- A one-way publish throughput test. It needs an agreed definition of what counts as a message before it can be compared with broker numbers.
