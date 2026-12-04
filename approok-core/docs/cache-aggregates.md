# Scalar cache counts

`WiCache.aggregate(query, options, handler)` evaluates a count on one store and returns
`ScalarAggregateResult`. It uses a dedicated versioned scalar protocol; no cache rows or
distinct identifiers are returned. The existing `query(...)` API still returns `EvalResult`
and supports its existing filtering, ordering, paging, pruning and MIN_BY/MAX_BY behavior.

| Builder | Meaning |
| --- | --- |
| `filter.end().count()` | Count all matching cache entries, including entries with null or missing fields. |
| `filter.end().count("personId")` | Count matching entries whose field resolves to a non-null scalar; duplicates count. |
| `filter.end().countDistinct("personId")` | Count distinct non-null scalar field values among matching entries. |

For values `P1, P1, P2, null`, the results are `4`, `3`, and `2`. A missing field is skipped
by both field counts. An empty existing cache or a filter matching nothing returns `0`.
Missing caches, non-store targets and resource failures return a failed `AsyncResult`.

```java
import com.approok.cache.query.aggregate.AggregateLimits;
import com.approok.cache.query.aggregate.AggregateOptions;
import com.approok.cache.query.expr.CacheQuery;
import com.approok.cache.query.expr.Q;

// Trusted application bindings, not model-selected physical fields or scope.
CacheQuery query = Q.and(
    Q.val("organizationId").eq(orgId),
    Q.val("companyId").eq(companyId),
    Q.val("generation").eq(readyGeneration),
    approvedFilter
).end().countDistinct("personId");

AggregateOptions options = new AggregateOptions()
    .setLimits(new AggregateLimits()
        .setMaxScannedEntries(50_000)
        .setMaxDistinctEntries(25_000)
        .setMaxDistinctBytes(4L * 1024 * 1024)
        .setMaxExecutionMillis(2_000));

cache.aggregate(query, options, result -> {
    if (result.failed()) {
        handleError(result.cause());
        return;
    }
    long count = result.result().getValue();
    showCount(count);
});
```

## Fields and predicates

Field counts accept a single dotted VALUE path, such as `person.id`. Strings, booleans and
numbers are scalars; arrays and objects at the counted field fail. COUNT_DISTINCT compares
strings case-sensitively and keeps strings, booleans and numbers separate. Numeric distinct
identity is decimal-normalized: `1`, `1L` and `1.00` are the same value, while the string
`"1"` is different. Large integer IDs do not go through `double` conversion. Non-finite
numbers and excessive numeric representations are rejected by distinct counting (maximum
4096 decimal digits and absolute scale 100000).

Scalar requests reject LIMIT, OFFSET, ORDER BY, pruning, custom result types and MIN_BY/MAX_BY.
They also reject array indices/wildcards and regex predicates. AND/OR/NOT, comparisons, IN,
EXISTS/IS_NULL and contains/starts-with/ends-with predicates reuse the existing matcher.
Existing row queries retain those other capabilities. Calling `query(...)` with a count
aggregation fails explicitly instead of treating it as MIN_BY/MAX_BY.

Filter validation is bounded to 256 expressions, depth 16, 16 segments per path, 128 characters
per segment, 256 IN candidates and 4096 characters per literal/pattern. Request JSON is limited
to 64 KiB. Unknown fields, duplicate fields, unsupported protocol versions and invalid/coerced
numeric representations are rejected. Existing matcher semantics remain in force: IS_NULL
also matches missing paths, and predicate numeric comparison uses the existing double-based
comparison. Validate domain-required fields and types in the loader; do not infer schema
validity from a count.

## Routing and consistency

For opt-in immutable publication and READY-bound counts, see
[Immutable cache snapshots](cache-snapshots.md). The guarantees below describe ordinary
`WiCache.aggregate`, whose behavior remains unchanged.

By default, clustered aggregate calls target the cache primary, even when the caller is a
replica. LOCAL caches target the local node. There is no random fallback or fan-out/summation.
An explicit `options.setTargetNodeId(storeNodeId)` selects one known store; the application
must establish that this store contains the complete scope it intends to query. A primary
that does not store the cache fails instead of counting its empty metadata copy. Default
primary calls verify ownership/readiness before and after worker evaluation; replies are
matched to the selected node and operation. This is not distributed consensus or freshness
validation.

The current PARTITIONED write path copies each record to the configured store group; it
does not shard keys. Aggregate results from different replicas must not be added. This API
does not implement global distinct across independently sharded datasets.

The scan observes the existing concurrent map, just like row queries; it is not a transaction
snapshot. Do not mutate a published generation while counting it. A generation predicate
does not certify complete loading, immutable data or source freshness. An empty LOADING
projection cannot be distinguished from a complete empty projection by this API alone.
The application must establish READY/completeness and revalidate its scope/generation before
displaying a result. No generation publisher, cache ACL, TTL, source invalidation, persistence
policy or database access is introduced by this feature.

## Store resource policy

Configure the receiving node before deployment:

```java
appRookConfig.setCacheAggregateLimits(new AggregateLimits()
    .setMaxScannedEntries(50_000)
    .setMaxDistinctEntries(25_000)
    .setMaxDistinctBytes(4L * 1024 * 1024)
    .setMaxExecutionMillis(2_000));
appRookConfig.setCacheAggregateMaxConcurrent(4);
```

These are also the defaults. Each effective limit is the smaller of the caller's request and
the store's policy. Local calls use the same policy. Admission counts running and scheduled
work on the existing worker group; excess work fails with BUSY rather than entering another
queue. Reads never enter the replication outbox and are not retried automatically.

The scan limit counts every visited entry, including non-matching rows. There is no index
pruning: a company predicate on a shared cache still scans that cache. Distinct entry/byte
budgets apply only to COUNT_DISTINCT. Bytes count UTF-8 string/canonical scalar representation
bytes, not total JVM heap; hash-table/object overhead and concurrent requests also consume
memory. COUNT and COUNT_FIELD use constant accumulator space; COUNT_DISTINCT uses O(U) space
for U distinct values. Scanning costs O(N × predicate cost).

The execution deadline includes worker queue wait and is checked cooperatively during the
scan, including after the last row. It is not a hard preemption/SLA for an individual getter
or predicate. Regex is excluded because it cannot honor these checks. The existing transport
timeout is separate: it completes the caller once, and late replies cannot complete it again.
It does not remotely cancel worker code; that code stops at its own deadline checks.

Failures use `AggregateException.Code` for validation, resource, store/target and response
errors; transport/scheduling failures retain their original cause. No partial count is returned.

## Wire and rollout

Protocol version 1 uses `TCP_COM_CACHE_AGGREGATE` (`0xBC5`) and a distinct reply code (`0xBC6`).
The payload is JSON inside the existing TCPMessage/framing transport. A successful reply has
only `protocolVersion`, `op`, `value` (long), and `evaluatedNodeId`. It contains neither entries
nor total-store metrics nor an unverified echoed generation. Existing row-query wire contracts
are unchanged. Request and reply dispatch require the current cluster socket; this is not
tenant authorization or a cache ACL.

Both callers and all selected/failover stores must run code that supports this protocol.
An older store does not understand the new message code and can time out; there is no fallback
to row queries. No Maven version bump, install or publication is implied by this source change.

## Connectionless checks

`ScalarAggregateEvaluatorTest`, `AggregateProtocolTest`, `CacheAggregateTest`, and
`CacheAggregateTransportTest` cover count semantics, compact values, scope/date filters,
numeric identity, invalid requests, limits, admission, target changes, payload ownership,
scalar-only framed replies and timeout/late-reply behavior. The transport tests use the
production framing and dispatch over in-memory links; they start no TCP listener or external
service. Existing cache/query and communication completion tests provide regression coverage.
