# Management resource performance history

`GET /traffic/resource-performance` uses the Management listener root path, HTTPS, and administrator authentication. A request without parameters returns `enabled` and the effective settings for this endpoint. Aggregate protocol and runtime history continues at `GET /traffic/performance`.

## Configuration

Add `telemetryConfig.performance.resources` to the existing performance configuration on Management and the nodes that should report resources. Both resource protocols are off by default. A resource protocol requires its corresponding aggregate protocol to be enabled on that node.

```json
{
  "httpEnabled": true,
  "eventBusEnabled": true,
  "maxResourcesPerNode": 32,
  "maxSeries": 256,
  "maxDiskBytes": 67108864
}
```

The resource policy accepts 1–64 resources per runtime, 1–4096 retained resource series on Management, and a dedicated disk budget of 16 KiB–1 GiB. A node holds at most the configured performance `maxPendingBuckets` per admitted resource. Resource history inherits the performance poll interval, permitted lateness, time resolutions, retention and tier limits, and query bucket limit. Its files live in `resource-performance-v1` under the performance storage directory. Resource admission and storage limits apply separately from protocol totals. Collection reports `partial` for a node report failure or source truncation and `budget_rejected` for a Management storage or series limit.

Management rotates through at most eight peers per poll. Each peer has at most one page in flight, with up to 32 closed intervals and a 1 MiB reply limit per page. The receiving transport copies bounded bytes and returns. Worker threads validate and persist each page before requesting another from that peer.

## Selecting a series

Every query supplies `protocol` (`HTTP` or `EVENTBUS`), `sourceNodeId` (the reporting runtime ID), `fromMs`, `toMs`, and `resolutionSeconds`. The UTC range is half-open and both endpoints must align to the resolution. Limits and available resolutions are in the capability response.

- HTTP requires the bare `listenerId` supplied by the HTTP server inventory. That ID identifies one bind attempt on the selected runtime. Supply its optional `historyKey` to include retained attempts for the same configured endpoint on the same unambiguous, stable node identity. Management checks the pair against current collection metadata or retained data for that exact ID before expanding the selection. An unknown listener has missing buckets. A mismatched key for a known listener returns HTTP 400. A dynamically assigned port has no stable listener key.
- EventBus requires the exact, URL-encoded `topic` and one reporting `sourceNodeId`. Topics are case-sensitive and up to 512 UTF-16 code units. Management stores an opaque topic key. A new node runtime has a separate topic series. System consumers are excluded.

## Interpreting points

The result includes the selection, `sourceState`, `collectionState`, `impactTrackingLimited`, and `buckets`. Each bucket includes `fromMs`, `toMs`, `coverage`, `finalized`, `observations`, `errors`, `aborted`, `errorRatePercent`, `latencySamples`, `p95Ms`, `p95Overflow`, `lastObservedAt`, `observedSourceMs`, `expectedSourceMs`, `observedSources`, and `latencyHistogram`.

- HTTP counts written terminal responses. The error numerator is HTTP 5xx. Aborted requests are reported in `aborted` and excluded from the error-rate denominator and latency histogram.
- EventBus counts a publish handler completion or a request's first terminal reply or thrown handler failure. The result counts once per delivery. A receiver cannot observe a sender-side timeout for a handler that never completes its reply. In a mixed-version cluster, one-way messages from older publishers lack the metadata needed to classify handler-only completion.
- A registered resource can report a measured zero for a closed interval. Its percent and p95 are null when there are no corresponding samples. Missing buckets have no observed coverage. Partial buckets include the measured portion and may have a registration boundary or an incomplete collection.
- p95 is the upper edge of the first latency bucket that reaches the 95th percentile rank. Rollups sum histogram bins and derive p95 from the result. The highest bin sets `p95Overflow` when the result exceeds the largest reported bound.
