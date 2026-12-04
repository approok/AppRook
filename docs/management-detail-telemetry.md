# Management detail telemetry

## Cache operation history

The authorized `GET /mgt/infrastructure/history?kind=CACHE` catalogue lists cache operation series with `resource.placement=CALLER`. Match a series by cache name, cache mode and reporting node. Query its opaque ID with `fromMs`, `toMs` and `resolutionSeconds`, aligned to a configured UTC tier. A caller can report operations even when the cache stores its rows on other nodes. The catalogue also lists the existing storage and ready-primary outbox series.

| Metric | Unit | Scope |
| --- | --- | --- |
| `CACHE_READS_PER_SECOND` | operations/s | Read invocations on the reporting runtime |
| `CACHE_WRITES_PER_SECOND` | operations/s | Write invocations on the reporting runtime |

Reads include `get`, `getAll`, `query`, `aggregate`, `getAllLocale` and `localQuery`. Writes include `put`, `remove` and `clear`. A request contributes once regardless of result or row count. A miss, an empty query and a failed request each contribute to the rate. Forwarding, retry, replica application, outbox work, snapshots and direct access through `store()`, `putLocal` or `clearLocal` are outside the caller metric. Hit and miss rates are outside this delivery.

Each observation covers elapsed monotonic time between sampler reads. An observation belongs to the UTC bucket containing its ending timestamp. The average weights each interval by its duration. The peak and last are interval rates. The response includes `observedSeconds` and the number of intervals for each rate. A bucket can include an observation that started before its UTC boundary. Its duration describes measured time attributable to the interval, so very short buckets are best used with a correspondingly short sample interval. An armed and idle cache reports zero. The first observation establishes a baseline. A skipped or overlong interval produces a gap or partial coverage. A primary change keeps the caller series on the originating runtime. A producer restart starts a new caller series. Reopening Management with the same store preserves committed series and ignores retried samples.

Set `telemetryConfig.infrastructureHistory.cacheRatesEnabled` to enable collection independently of `cachesEnabled`, which controls storage and outbox gauges. The rate flag defaults to false in applications. Producers use `sampleIntervalMs` and a separately bounded selection of up to `maxResourcesPerNode` registered caches. Management uses the existing infrastructure storage directory, poll and buffer limits, query limits, tier retention, and disk and series budgets. Both metric families share that storage budget. Telemetry Health exposes the effective flags. Collectors request the extra wire fields explicitly so an older collector can continue to read its existing gauge reports. The example profile enables both families. [Example configuration](../approok-examples/src/main/resources/examples/configs/telemetry-infrastructure-history-v1.json)

## QueueCache operation history

The authorized `GET /mgt/infrastructure/history?kind=QUEUE` presents `QUEUE_ENQUEUE_PER_SECOND` and `QUEUE_DEQUEUE_PER_SECOND` in records/s on `CALLER` series. The depth series retains its store or ready-primary identity. A successful `put`, `putVal` or local eviction-enabled put contributes one admitted record. A successful `remove` contributes the number of distinct keys removed by the logical operation. This covers batch removals, including the application path used by the demo to consume orders. An empty removal, a failed request and a rejected insertion contribute zero. Capacity evictions and clears are outside the dequeue counter. A request forwarded to a primary or applied at multiple replicas retains one origin contribution.

`telemetryConfig.infrastructureHistory.queueRatesEnabled` is independent of the queue-depth and cache settings. It defaults to false and is enabled in the standard demo. Queue and cache operation histories share the configured per-node resource cap. Storage gauges have their own allocation under the same cap value. Queue windows, UTC placement, duration weighting, restart and measured-zero semantics follow cache operation history.

## QueueWorker execution history

The QUEUE catalogue lists each measured worker with `resource.placement=WORKER` and `resource.instanceId`, matching the existing QueueWorker detail identity on the reporting node. `metrics.QUEUE_WORKER_WAITING` and `metrics.QUEUE_WORKER_RUNNING` describe `NEW` and `IN_PROCESS` entries seen during the worker's regular poll. An eligible local store or ready primary can report these gauges. A stale observation or unavailable store leaves a gap. The history sampler reuses that observation.

Each bucket's optional `worker` object contains `completed`, `failed`, `executionP95Ms`, `executionLatencySamples`, `executionP95Overflow`, `observedSeconds` and `partial`. Outcomes count each execution's first terminal signal. Execution begins immediately before the handler runs and ends on its first finish, release, fail or thrown error. The duration includes asynchronous work before that signal. An execution with no terminal signal does not supply a latency observation. Coarse tiers merge bounded histogram bins before calculating p95. The reported value is a bin upper bound, and the overflow flag denotes latency above the final bound. A measured idle bucket has zero outcomes and an absent p95. A new worker instance starts a new series.

Use `queueWorkerHistoryEnabled` under `telemetryConfig.infrastructureHistory` to enable worker history independently. `maxWorkersPerNode` ranges from 1 to 8 and defaults to 8. The existing poll, sample interval, disk, series and tier settings apply. History is off in standard applications and on in the standard demo.

## Telemetry producer history

The authorized `GET /mgt/infrastructure/history?kind=PRODUCER` catalogue exposes one series per observed node and pool counter epoch. Its `resource.placement` is `PRODUCER` and `resource.instanceId` identifies the epoch. The metric keys are `PRODUCER_QUEUE_DEPTH` and `PRODUCER_QUEUE_CAPACITY` in records, plus `PRODUCER_SUBMITTED_PER_SECOND` and `PRODUCER_DROPPED_PER_SECOND` in records/s.

The sampler uses the existing `WiTelemetryPool.health()` snapshot for queue depth, cumulative submissions and the six cumulative drop reasons. Capacity comes from the current pool configuration. Submission counts records handed to EventBus for publication. Collector delivery has its own counters. The sampler sends its measurements through the infrastructure report path. The first observation establishes a rate baseline and already supplies depth and capacity. An elapsed window with no counter change reports zero. A missing pool or elapsed window beyond twice the sample interval leaves a gap in the affected history. Pool replacement and counter reset start a distinct epoch with a fresh rate baseline. Rates use observed-time weights. Depth and capacity use sample averages.

Enable collection with `telemetryConfig.infrastructureHistory.producerHistoryEnabled`. It defaults to false. The existing sample interval, buffer, tier retention and disk/series limits apply. Telemetry Health continues to expose its live snapshot alongside the effective opt-in setting. The standard demo enables history.

## Follow-up deliveries

| Delivery | Collection and dependency | Acceptance |
| --- | --- | --- |
| Consumer topic errors and p95 | Partition the existing EventBus completion observations by bounded topic/consumer identity on the consumer node. Reuse the mergeable latency histogram. | Drive successful, failed and asynchronous replies through a known topic. Compare the result with protocol-wide history and exercise topic cardinality limits. |
| HTTP listener errors and p95 | Add stable listener identity to existing decoded-request completion measurements. Preserve the listener's current status and abort semantics. | Compare two listeners with 2xx, 4xx, 5xx and aborted requests. Verify 5xx rate and p95 with protocol-wide history present. |
| TCP listener directions and connections | Collect accepted listener bytes received and sent, connection opens/closes and active connections using existing listener counters. Combine deltas and gauges according to their units. | Run bidirectional payloads and connection churn on two listeners. Check bytes, direction, active gauges and runtime rollover. |

Each delivery needs an opt-in config field, a bounded series key, startup and missing-coverage behavior, and an authorized catalogue entry before the detail UI exposes the metric.
