# Runtime, EventBus and cache

A worker pool belongs to the node. A queue's overflow policy belongs to the queue. Use the startup file to configure the first and the cache registration API to configure the second. The two can affect the same invoice worker at different points in its lifetime.

## Size the runtime

Use this fragment inside a startup file. One context thread runs callbacks. Two worker threads are available for work submitted to the worker pool. The invoice lesson separately reads its own `application.concurrency` to choose how many jobs its worker can process concurrently. [Runtime settings](../../../approok-core/src/main/java/com/approok/core/app/AppRookConfig.java) · [Invoice worker profile](../../../approok-examples/src/main/resources/examples/queue/invoice-worker.json)

```json
{
  "appRookConfig": { "contextThreadCount": 1, "workerThreadCount": 2 }
}
```

When the entire runtime block is absent, `AppRookConfig.defaultConfig()` sets both counts to `80`. Supplying a block uses JSON decoding on a new configuration object. An omitted count in that object starts at `0` and is passed to the event loop group. Specify both positive counts when you want a particular pool size. In Java, start with `AppRookConfig.defaultConfig()` and change the counts you want to override. [Factory and decoder](../../../approok-core/src/main/java/com/approok/core/app/AppRookConfig.java) · [Pool construction](../../../approok-core/src/main/java/com/approok/core/Context.java)

## Set EventBus boundaries

| Field in `eventBusConfig` | Default | What it controls |
| --- | --- | --- |
| `timeout` | `60000` ms | Response wait for local and remote requests in 0.2.0. In 0.1.0 it applies to remote requests. |
| `exploreTimeout` | `10000` ms | Time budget for finding the remote consumer before sending. Increase it only if the delay occurs during lookup. |
| `requestQueueSize` | `100` messages | Capacity of the per-topic queue used while the EventBus resolves a destination. Its construction uses `ACCEPT_NEW` even though the config bean exposes `queueSizeMode`. |
| `accessEntry` | Unset in a decoded `{}` | Access entries for local consumers. The Java `defaultConfig()` factory explicitly installs an “any” entry. |
| `quietUnhandledDeniedTopics` | Empty set | Exact topics for which the bus can suppress logging of unhandled denied messages. Access checks still apply. |

A wait for a callback in your own Java code can also have a deadline. Set it according to what that call measures. [EventBus config](../../../approok-core/src/main/java/com/approok/core/eventbus/EventBusConfig.java) · [Queue construction and dispatch](../../../approok-core/src/main/java/com/approok/core/eventbus/EventBus.java) · [Request/reply behavior](../api/eventbus-request-reply.md)

## Decide what a node may store

| Field in `appRookConfig` | Default or range | Effect |
| --- | --- | --- |
| `cachePersistenceDirectory` | `null` or a nonblank directory path | Enables the write-ahead journal for supported distributed caches on this node. Reuse the directory on restart to recover state. Local caches stay in memory. |
| `cacheJournalMaxBytes` | `268435456` bytes per cache, minimum `4096` | Caps the journal. Allow disk space for a temporary file during compaction. |
| `cacheAggregateMaxConcurrent` | `4`, positive integer | Limits concurrent aggregate operations. |
| `cacheAggregateLimits` | `maxScannedEntries: 50000`, `maxDistinctEntries: 25000`, `maxDistinctBytes: 4194304`, `maxExecutionMillis: 2000` | Bounds the scan, distinct-value working set and execution time. |
| `cacheSnapshotPolicy` | `maxRows: 25000`, `maxSerializedBytes: 16777216`, `maxSnapshotBytes: 67108864`, `maxTotalBytes: 134217728`, `maxSnapshots: 8`, `maxConcurrentPublishes: 1`, `maxPublishMillis: 5000` | Bounds publication and retained snapshots. Use these settings on the node that holds the snapshot. |

[Persistence and recovery](../../../approok-core/docs/cache-persistence.md) · [Aggregate budgets](../../../approok-core/src/main/java/com/approok/cache/query/aggregate/AggregateLimits.java) · [Snapshot policy](../../../approok-core/src/main/java/com/approok/cache/snapshot/SnapshotPolicy.java)

## Configure one named cache or queue in Java

This extract from the stock lesson registers a local cache on an already deployed application. `createOrGetCache` returns the existing cache when that name is already registered.

```java
var config = new CacheConfig<Integer>("stock").setCacheMode(CacheMode.LOCAL);
AppRookCacheConfig<Integer> settings = config;
System.out.println(settings.getName());

Promise<Cache<Integer>> created = Promise.promise();
app.caching().createOrGetCache(config, created::complete);
```

Since 1.0.0, use `AppRookCacheConfig<V>` to read settings from a `CacheConfig<V>`, `QueueCacheConfig<V>`, or an existing `WiCacheConfig<V>` implementation. The variable refers to the original configuration, so you can make further settings changes through the concrete type. Existing implementations and APIs using `WiCacheConfig<V>` remain supported throughout 1.x.

Register a queue with `createOrGetQueueCache(queueConfig, handler)` using a `QueueCacheConfig<V>`. To look up an existing cache, use `getCache(String)` or pass an existing `WiCacheConfig<V>` to `getCache(WiCacheConfig<V>)`. Both look up the name and return `null` when it is absent. [Cache settings API](../../../approok-core/src/main/java/com/approok/cache/AppRookCacheConfig.java)

| Choice at registration | Behavior |
| --- | --- |
| `CacheMode.LOCAL` | Keeps entries on the registering node. |
| `CacheMode.REPLICATED` | The default cache mode. Replicates entries to eligible stores selected by `cacheGroup`. |
| `CacheMode.PARTITIONED` | Uses `storeGroup` for store eligibility. The distributed stock lesson uses a named store. Explicit partitioning adds a layout with `partitionCount`, `copiesPerPartition`, key strategy and failure-domain policy. The `PartitioningConfig` defaults to disabled, with 256 partitions and two copies when enabled using those counts. |
| `replication` | Bounds pending delivery entries and bytes, retry attempts, retry delay and receipt storage. |
| `QueueCacheConfig` | `maxSize` defaults to `1000` entries and accepts `-1` for unlimited capacity. `queueSizeMode` defaults to `ACCEPT_NEW`. When full, `ACCEPT_NEW` evicts the oldest entry, `HOLD_EXISTING` rejects the new entry and `CLEAR_ALL` clears the queue before admitting the new entry. |

[Cache configuration](../../../approok-core/src/main/java/com/approok/cache/CacheConfig.java) · [Partition layout](../../../approok-core/src/main/java/com/approok/cache/PartitioningConfig.java) · [Replication limits](../../../approok-core/src/main/java/com/approok/cache/CacheReplicationConfig.java) · [Queue configuration](../../../approok-core/src/main/java/com/approok/cache/QueueCacheConfig.java) · [Overflow modes](../../../approok-core/src/main/java/com/approok/core/type/QueueCapacityMode.java)

## Run the example

With the [examples classpath](README.md#run-your-first-configuration), run `java -cp "$exampleCp" com.approok.examples.cache.DistributedCacheExample`. The store holds two stock entries. The client queries for quantities below five and receives the one matching row from the store. To see the effect of a node-level persistence directory, follow the separate restart lesson. [DistributedCacheExample.java](../../../approok-examples/src/main/java/com/approok/examples/cache/DistributedCacheExample.java) · [Distributed query lesson](../../../approok-examples/README.md#query-a-distributed-cache) · [Recovery lesson](../../../approok-examples/README.md#recover-a-persistent-cache-after-restart)
