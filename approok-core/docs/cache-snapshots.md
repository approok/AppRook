# Immutable cache snapshots and READY counts

`context.caching().snapshots()` provides bounded, ephemeral, immutable views on one
explicit target node. Ordinary `WiCache` operations, mutable `store()`, cache replication,
WAL, row queries and ordinary scalar aggregates retain their existing behavior.
Snapshot views have a separate namespace and are not returned by `getCache()`.

The target must opt in before deployment:

```java
import com.approok.cache.snapshot.SnapshotPolicy;

appRookConfig.setCacheSnapshotPolicy(new SnapshotPolicy().setEnabled(true));
```

Storage is disabled by default. A caller may route to an enabled target without enabling
snapshot storage on itself. No random target selection, primary fallback or replica sum
is performed. All participating callers and selected targets must support the snapshot
protocol; an older target may time out. No ordinary-cache fallback occurs.

## Public API

The snapshot types are in `com.approok.cache.snapshot`. Use `com.approok.cache.CacheSnapshots` to manage them.

| Call | Result |
| --- | --- |
| `begin(scopeKey, targetNodeId, expectedTicket, generation)` | `Future<SnapshotTicket>` |
| `publish(ticket, completeRows)` | `Future<ReadySnapshot>` |
| `aggregate(ready, query, limits, handler)` | `Handler<AsyncResult<SnapshotCount>>` |
| `invalidate(ticket)` | `Future<Void>` |
| `cancelBegin(scopeKey, targetNodeId, expectedTicket, generation)` | `Future<Void>` |

`completeRows` is a `List<SnapshotRow>`. Each row is `new SnapshotRow(String key,
Map<String, Object> value)`. Values support JSON scalars, nested string-keyed maps and
lists, including explicit nulls. Arbitrary Java objects/getters are not supported.
Duplicate row keys fail. Local calls also copy the input before returning; mutating the
original maps/lists afterwards cannot change the published view. Numbers are decoded
as exact decimal values, preserving distinct integer identity above 2^53.

`aggregate` accepts the same count builders and `AggregateLimits` as ordinary scalar
aggregates. Its result exposes `value()`, `op()` and `snapshot()`, with no rows or distinct
values. Both kinds of counts share the receiving node's scalar admission and work limits.

```java
import com.approok.cache.query.aggregate.AggregateLimits;
import com.approok.cache.query.expr.CacheQuery;
import com.approok.cache.snapshot.SnapshotRow;
import java.util.List;
import java.util.Map;
import java.util.UUID;

var snapshots = context.caching().snapshots();
String generation = UUID.randomUUID().toString(); // unique per load attempt
snapshots.begin("authorized-org/company/employment", targetNodeId, null, generation)
    .onSuccess(ticket -> {
        // Example complete source set. In production, finish and validate ALL source
        // rows/pages first; on source failure invalidate(ticket), without counting.
        var rows = List.of(
            new SnapshotRow("employment-1", Map.of("personId", "P1")),
            new SnapshotRow("employment-2", Map.of("personId", "P1")),
            new SnapshotRow("employment-3", Map.of("personId", "P2")));
        snapshots.publish(ticket, rows).onSuccess(ready -> {
            snapshots.aggregate(ready, CacheQuery.all().countDistinct("personId"),
                new AggregateLimits(), result -> {
                    if (result.failed()) reportFailure(result.cause());
                    else reportCount(result.result().value()); // 2 for this complete set
                    // Release this attempt when no longer needed.
                    snapshots.invalidate(ticket).onFailure(error -> reportCleanup(error));
                });
        }).onFailure(error -> {
            snapshots.invalidate(ticket).onFailure(cleanup -> reportCleanup(cleanup));
            reportFailure(error);
        });
    }).onFailure(error -> {
        // Exact original arguments permit cleanup even when BEGIN's ACK was lost.
        snapshots.cancelBegin("authorized-org/company/employment", targetNodeId, null, generation)
            .onFailure(cleanup -> reportCleanup(cleanup));
        reportFailure(error);
    });
```

`reportFailure`, `reportCleanup` and `reportCount` represent application result handling. Server-owned scope and
generation filters and authorization remain the application's responsibility.

## Publication and races

`expectedTicket=null` creates an absent scope. Reloading an existing scope requires its
current ticket and a new generation ID. BEGIN atomically makes the previous READY view
unavailable. A failed reload never restores that previous view as current data.

A ticket includes the target, service incarnation and a fresh revision. Only its current
LOADING state may publish. Decode and validation build an independent immutable map;
the target installs that map and READY identity together, before acknowledging success.
Incomplete arrays, invalid rows, duplicate keys, limit errors or scheduling failures do
not expose a partial map. Empty *successfully published* data counts as zero. Missing,
LOADING, PUBLISHING, FAILED or stale identities fail.

A scan pins the exact READY map and checks the current identity both before scanning
and at completion. An intervening reload, invalidate, owner loss or service shutdown
rejects the result. The final check is the successful read's consistency point; it does
not guarantee that no later database update or invalidation can happen before delivery.

## ACK loss, cleanup and lifetime

- A publish timeout has an unknown outcome: the target may already have published.
  Without a successful publication ACK/`ReadySnapshot`, do not count. Invalidate the
  ticket or begin a new generation using it as the expected fence, then reload fully.
  Publish is not automatically retried or put in the cache outbox.
- A lost BEGIN ACK can be recovered by repeating its exact original arguments while
  that same attempt and owner connection remain current. This returns the same ticket
  and does not move READY back to LOADING. There is no historical receipt table.
- `cancelBegin` removes a matching current attempt even without a returned ticket.
  An absent scope succeeds; a different current attempt fails with STALE. Stop retrying
  the canceled BEGIN. Cancellation orders against requests already sent on that same
  connection; it cannot cancel future or concurrently submitted new BEGIN calls.
- Remote views belong to the node/socket that began them. Native socket close and
  existing topology departure/replacement events remove that owner's views. An old
  socket's late close cannot remove a replacement owner's newer view. Reconnection
  requires a fresh load; handles are not portable across owner loss.
- Local views remain until explicit invalidate/cancel or service shutdown. Applications
  must clean up failed loads and completed requests, even when their worker process
  remains alive. There is no idle timer, lease or background retry mechanism.
- Target restart creates a new service incarnation, invalidating old tickets even if
  the node ID is reused. Snapshots are never written to WAL or copied to another node.
  Authority loss requires an explicitly selected target and a complete reload.

## Resource limits

Configure before deployment; policy changes are not a runtime lifecycle operation.

| Target policy | Default |
| --- | --- |
| Rows per view | 25,000 |
| Entire publication payload, including header | 16 MiB |
| Estimated decoded bytes per view | 64 MiB |
| Total resident plus reserved accounted bytes | 128 MiB |
| Current scope slots, including loading/failed | 8 |
| Admitted decode/publication tasks, including worker wait | 1 |
| Cooperative publication deadline, including worker wait | 5 seconds |

Before copying/decoding a large payload, the target reserves its configured maximum
decoded-view allowance plus twice the incoming payload length. Insufficient budget
fails with CAPACITY; publication concurrency excess fails with BUSY. On success this
reservation becomes the actual estimated view cost; on failure it is released.
Invalidated views pinned by readers remain charged until those readers finish. A
canceled queued publication retains its reservation until its worker releases the
captured payload. Canceling work cannot evade the memory bound by admitting new work
while old work still owns data.

The estimate charges maps, entries, strings, lists and numbers. It is **not a measured
JVM heap maximum**. Caller-owned source rows, serializer/framework overhead, Netty
buffers and GC retention also consume memory. The caller separately bounds concurrent
encoders and serialized payload size. Existing TCP framing accumulates a frame before
the snapshot handler's limit check; this feature does not establish a network-wide
frame/heap denial-of-service limit.

Values are limited to depth 16, 64 fields per object, 1,024 elements per list, 4,096
characters per string, 128 numeric text characters and absolute decimal scale 100,000.
Control/query JSON is limited to 64 KiB; the publication header is limited to 4 KiB.
Unknown/duplicate fields, invalid versions, coercions and trailing data fail.

Snapshot scanning has the existing O(N × predicate cost) cost. COUNT/COUNT_FIELD use
constant accumulator space; COUNT_DISTINCT uses O(U) additional space within its
distinct budgets. Publication is O(N); making the prepared view visible is a constant
time state change. Deadlines are cooperative, not hard worker preemption.

## Scope of the guarantee and checks

READY certifies the immutable set accepted at this target. It cannot certify that the
loader read every source record, validated business fields, used a consistent database
snapshot, covered every writer or checked current authorization. A caller-supplied row
count or generation string is not such proof. Those conditions must be enforced before
publication and when consuming the result.

The wire uses separate CONTROL (`0xBC7/0xBC8`), PUBLISH (`0xBC9/0xBCA`) and snapshot
AGGREGATE (`0xBCB/0xBCC`) request/reply pairs. Current cluster socket checks apply; they
are not tenant authorization. Ordinary row-query and scalar v1 wire formats are unchanged.

`CacheSnapshotTest`, `CacheSnapshotProtocolTest` and `CacheSnapshotTransportTest` cover
immutable data, all three counts, empty/absent/loading distinctions, budgets, concurrent
BEGIN, late publication/cancel, ACK loss, socket replacement/close, shutdown/restart,
malformed data and shared scalar admission. Transport tests exercise production framing
and dispatch over in-memory links registered on real event loops, without binding a port
or opening a TCP connection. Existing cache, scalar and communication tests provide
regression coverage. This feature's source version remains 9.3.17; test execution does
not install or publish a Maven artifact.
