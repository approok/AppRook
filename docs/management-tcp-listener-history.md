# TCP listener activity history

Enable `telemetryConfig.resourceHistory.tcpListenerDetails` on Management to retain TCP listener activity. The setting is optional and defaults to off. Management reuses the TCP diagnostics already fetched by Workload History.

```json
{
  "enabled": true,
  "maxDiskBytes": 16777216,
  "maxSeries": 256
}
```

The detail store uses its own disk and series budget under `tcp-listener-metrics-v1` in the resource history directory. Disk capacity can be 64 KiB–256 MiB and retained series can be 1–4096. Each source node contributes at most 128 listeners per poll. The store uses Workload History's poll interval, 15-second, 60-second and 300-second resolutions, retention windows, aligned UTC ranges and query bucket limit. Existing per-node and per-listener total KiB/s use the original Workload History data.

## Management API

The administrator-only `GET /nodes/workload-history` capability response includes `tcpListenerMetricsEnabled`. Query with `kind=TCP`, the reporting runtime's `nodeId`, the TCP inventory's `id` as `key`, optional inventory `historyKey`, `fromMs`, exclusive `toMs`, and `resolutionSeconds`. Prefix the request with the Management listener root path.

When enabled, a TCP selection includes `tcpCollectionState` and a `tcp` object per bucket. Its five fields use the existing `{value,samples,partial}` shape.

| Field | Measurement |
| --- | --- |
| `readKiBPerSecond`, `writeKiBPerSecond` | Separate cumulative byte deltas divided by measured elapsed seconds and 1024. Rollups sum deltas and measured durations before dividing. |
| `activeConnections` | Average of the active connection gauge readings during the bucket. |
| `openedConnections`, `closedConnections` | Sum of the cumulative counter deltas in the recorded intervals. |

An interval belongs to the UTC bucket containing the source timestamp of its closing snapshot. Individual event timestamps are unavailable from snapshots. Delta coverage uses the measured interval durations and records gaps explicitly. Active connections use the sampling cadence for coverage. A valid zero delta or zero gauge is reported as zero. Missing comparisons are null with zero samples. When a valid subset is available the bucket includes its value and sets `partial`. A missing snapshot clears the baseline, as does a new runtime or listener attempt. Decreasing counters invalidate their affected intervals. The current reading becomes the next baseline. Non-increasing timestamps and intervals beyond 60 seconds provide no counter delta.

Rates and counts never take a delta across different TCP listener IDs. A known `historyKey` can include previous attempts of the same configured listener on one unambiguous stable node. The selected listener and key must be observed together or appear together in retained data. Exact routing remains available using the listener ID. If the separate TCP store exceeds its limits, the original Workload History response can still supply `rates` and `resource`.
