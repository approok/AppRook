# EventBus request and reply

The [B1 benchmark](README.md#b1-eventbus-requestreply) measures completed echo requests. The two-process loopback test verifies the transport before measurements on separate machines.

Pin the AppRook and benchmark artifacts to the same source revision. Record the full commit in `APPROOK_BENCH_COMMIT`, the artifact checksums, Java 21 build, JVM flags, thread counts, effective profile, hardware and network for each role. A working tree with additional changes needs a separate build identifier. Keep credentials out of JVM arguments, command logs and published results.

| Case | Required observations |
| --- | --- |
| One JVM | One member, `--route=local`, zero remote workers. The driver also registers the echo consumer. |
| Two members | One driver and one echo worker on separate machines, exactly two members and one remote responder matching the worker. Use lookup routing with authenticated TCP Discovery and Node TCP. Confirm the effective Production profile on both members. |

The [matrix](scripts/run-b1-matrix.ps1) checks the single-JVM case with three fresh processes, 64-byte verified echoes, 20 requests/s, eight outstanding requests at most, 1 s warmup, 3 s sampling and a 3000 ms request timeout. It uses two active processors, two worker threads and a 32–192 MiB heap. This short check offers about 60 scheduled requests per sample window, too few to characterise tail latency.

**Topology matters.** The HTTP driver waits for workers plus two members. Its HTTP Discovery server is a separate member. The optional HTTP loopback cases therefore create three or four members. The [two-member loopback check](README.md#run-the-two-member-loopback-check) configures [TCP Discovery and Node TCP](../docs/developer/configs/network.md#cluster-membership-and-peer-connections) on the two participants, with a shared cluster UUID, distinct member identities and certificates matching each advertised address. Verify the discovery and transport identities, membership and responding worker before accepting the run.

### Two-member loopback inputs

The [offline pair check](README.md#check-a-two-member-configuration-offline) describes the controlled local rehearsal. Its two members share a host. The distributed comparison requires separate machines for the driver and worker.

| Role | TCP Discovery | Node TCP | Echo consumer |
| --- | --- | --- | --- |
| Driver | 127.0.0.1:45301 | 127.0.0.1:44301 | None |
| Worker | 127.0.0.1:45302 | 127.0.0.1:44302 | One |

Use only the other member's exact discovery address as a peer. Do not add an HTTP discovery process, subnet or port range. For each member the expected URI SAN is `urn:approok:cluster:<clusterId>:member:<memberId>`. The server certificate must also cover 127.0.0.1. The four client/server settings for both TCP transports must use that member's identity and validate peers. The template declares this intent. Only a real handshake and observed membership can establish it.

The `b1-pair` driver checks both live TLS sessions and exactly two members before the probe and after drain. It checks the response node ID and socket on the probe and every reply. The result records both member counts, the negotiated TLS versions, worker ID, topology events and per-node sample counts. A membership change or channel replacement invalidates the run. Keep the role logs for rejection diagnostics.

### Comparable measurements

For an initial latency comparison, use the same Java 21 build and matrix JVM flags on both sides. Use the following B1 driver settings, with `--route=local` in one JVM or lookup routing after the authenticated two-member path is available.

```text
--payload-bytes=64 --verify-echo --rate=0 --inflight=1 --warmup-s=10 --duration-s=30
--context-threads=2 --worker-threads=2 --timeout-ms=3000
```

Keep the worker's default echo body. Run at least three independent repetitions per configuration with separate output directories. Closed loop at one outstanding request isolates latency. Its throughput describes that concurrency level only. For fixed-rate comparisons, record the same offered rate and inflight cap for both cases. Inline local replies may complete before the next send. A configured inflight cap alone does not establish concurrency.

- Across warmup, measurement and drain, require a successful probe, positive sent count, equal sent and received counts, no response failures, drops or echo mismatches, and completed drain.
- Within the sample window, require positive successes, zero failures, a nonempty histogram and a latency count equal to successes. Throughput is sample successes divided by sample seconds. The warmup and drain counts are excluded from this calculation.
- Retain raw JSON and compressed histograms when produced, plus diagnostics for rejected runs. Report the throughput (requests/s), mean latency, p50, p95, p99 and p99.9 in microseconds, sample counts, errors and losses for every run. Include the median and spread across repetitions. Keep open and closed loop results separate. The merge command combines simultaneous drivers only.
