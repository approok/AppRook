# AppRook benchmarks

Reproducible benchmarks for the AppRook claims that matter most: EventBus throughput over the TCP mesh (B1) and method-level scaling of a data-heavy job (B3). Every run writes a JSON file with its parameters, the JVM and host it ran on, the AppRook commit, and the full latency histogram.

The module is not part of the root reactor, so a normal `mvn package` at the repository root does not build it.

## Rules for publishable numbers

- Scenario code, scripts and settings live in this directory. A published number names the commit it ran on.
- Hardware, network, JVM flags and AppRook settings are published with the result.
- Competitors run on the same machines with documented, reasonable settings. If a competitor's maintainers point out a better setting, rerun and publish both.
- Report the median of at least three runs plus p99 and p99.9 latency. Never report only the best run.
- Load generators never share a machine with the system under test.
- `scripts/run-local.sh` runs everything on one machine. Use it to check the harness, not to produce numbers.

## Build

```sh
mvn -pl approok-web -am install -DskipTests
mvn -f benchmarks/pom.xml package
```

The classpath for every command below is `benchmarks/target/approok-benchmarks-0.2.1.jar:benchmarks/target/dependency/*` (use `;` on Windows). Set `APPROOK_BENCH_COMMIT=$(git rev-parse --short HEAD)` so result files record the commit.

## Roles

Every process is an AppRook cluster member. Membership uses HTTP discovery, and EventBus traffic uses the persistent TCP connections between members.

| Command | What it does |
| --- | --- |
| `discovery --host=<ip> --http-port=18080` | Runs the discovery server. One per cluster. Prints the URL to pass as `--discovery`. |
| `worker --discovery=<url> --host=<ip>` | Serves the B1 echo method. With `--data=<dir> --parallel=N` it also serves the B3 mizan method on N threads. |
| `driver b1 --discovery=<url> --host=<ip> --expect-workers=N ...` | Generates B1 load and writes `results/b1-*.json`. |
| `driver b3 --discovery=<url> --host=<ip> --expect-workers=N --data=<dir>` | Runs one B3 job and writes `results/b3-*.json`. |
| `mizan-gen --data=<dir> ...` | Writes the synthetic e-Defter data set. |
| `mizan-reference --data=<dir>` | Runs the same mizan method serially in one process. |
| `mizan-checksum --csv=<file>` | Checksums a result produced elsewhere, for example by PostgreSQL. |
| `merge <b1-result.json> ...` | Combines the results of parallel B1 drivers into one throughput and latency figure. |

`--host` is the address other members use to reach this process. Thread counts default to the number of CPUs and can be set with `--context-threads` and `--worker-threads`.

## B1: EventBus request/reply

Each worker registers an echo consumer. The driver keeps `--inflight` requests outstanding (closed loop), or with `--rate=<req/s>` sends on a fixed schedule and measures latency from the intended send time, so queueing delay is counted.

| Option | Default | Meaning |
| --- | --- | --- |
| `--payload-bytes` | 256 | Request size. The reply has the same size unless the worker sets `--reply-bytes`. |
| `--inflight` | 64 | Outstanding requests per driver. |
| `--rate` | 0 | Requests per second for open-loop runs. 0 means closed loop. |
| `--warmup-s` / `--duration-s` | 10 / 30 | Warmup is discarded. |
| `--route` | `lookup` | `lookup` uses the public `EventBus.request` API, which chooses a consumer node for every request. `direct` resolves the consumer nodes once and sends over the same TCP path, round robin. The difference is the cost of per-request routing. |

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
