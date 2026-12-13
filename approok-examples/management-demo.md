# Management reference cluster

`ManagementDemoLauncher` starts ten AppRook JVMs on `127.0.0.1`. It waits for discovery before starting the other nodes. Before announcing readiness, it verifies gateway routing, Payments HTTPS with certificate and hostname verification, a remote EventBus round trip, and framed TCP requests and replies on both application listeners. It also checks JWT issuance and verification and access to Management setup or sign-in.

| Node | Default endpoint or role |
| --- | --- |
| Discovery | `http://127.0.0.1:19800/dsc/` |
| Gateway | `http://127.0.0.1:19801/api/` |
| Auth | `http://127.0.0.1:19802/auth/` |
| Orders REST | `http://127.0.0.1:19803/orders/status` |
| Inventory REST | `http://127.0.0.1:19804/inventory/status` |
| EventBus | Handles `demo.events.process` and runs the local order inbox and queue worker |
| Management | `https://127.0.0.1:19805/mgt/ui/` |
| Catalog REST and TCP | `http://127.0.0.1:19807/catalog/status` and `127.0.0.1:19821` |
| Payments REST | `https://127.0.0.1:19808/payments/status` |
| Shipping REST and TCP | `http://127.0.0.1:19809/shipping/status` and `127.0.0.1:19822` |

## Start and inspect

From the repository root in PowerShell with JDK 21 or 25 and Maven.

```powershell
mvn -pl approok-examples -am -DskipTests clean package
$exampleCp = 'approok-examples/target/classes;approok-examples/target/dependency/*'
java -cp $exampleCp com.approok.examples.management.ManagementDemoLauncher
```

Use `:` as the classpath separator on macOS and Linux. In Eclipse, import the Maven reactor projects and run `com.approok.examples.management.ManagementDemoLauncher` as a Java Application with the workspace Maven dependencies on its classpath. Program Arguments `19600` put the console at `https://127.0.0.1:19605/mgt/ui/`. Without arguments it uses the endpoints in the table. The launcher prints the console URL and run directory. Management and Payments use separate loopback certificates in `management-cert.pem` and `payments-cert.pem`.

When you open the console in a new run directory, AppRook Management shows **Create administrator**. Copy the one-time code from `management-user.wli.setup-code`, choose a username and password, and submit the form. Sign in with the account you just created. Management consumes the setup code and writes the password verifier to `management-user.wli`.

### Set the console appearance

On the sign-in page or in the console header, choose **Light** or **Dark**. Reload the page or sign out to check that the selection stays in effect. Choose **System** to clear the preference and follow the operating system again, including changes while the page is open.

The preference is shared by accounts using the same browser profile, protocol, host and port. The browser stores only the theme choice. If storage is blocked, you can still sign in and switch themes for the current page. Initial administrator setup always uses its original light appearance.

Select **Collapse menu** on desktop. Use Tab to reveal each icon's label, then Enter to open a page. Select **Expand menu** to restore the labels. Open **MQTT** to choose Overview, Brokers or Message flow. On small screens, open **Menu** and press Escape to close it or select a destination to focus its content. Menu layout resets when you sign out.

### Exercise the demo

Send these requests while the demo runs:

```powershell
curl.exe http://127.0.0.1:19801/api/orders/status
curl.exe http://127.0.0.1:19801/api/inventory/status
curl.exe http://127.0.0.1:19801/api/catalog/status
curl.exe http://127.0.0.1:19801/api/shipping/status
curl.exe http://127.0.0.1:19801/api/orders/dispatch
$demoRun = '<run directory printed by the launcher>'
curl.exe --cacert (Join-Path $demoRun 'payments-cert.pem') https://127.0.0.1:19808/payments/status
```

The dispatch request travels from Gateway to Orders, then across the cluster to the EventBus consumer. The reply names the consumer under `processedBy`. Orders, Inventory and the EventBus worker emit AppRook telemetry during these calls. The auth node contains a temporary account named `demo`. Its password is in `auth-demo-password`. The launcher verifies that `/auth/login` issues a signed JWT and that `/auth/verifyToken` accepts it.

Each traffic flow repeats independently two seconds after its previous request finishes. The launcher opens a fresh AppRook TCP connection for each message to Catalog or Shipping, verifies the reply ID and echoed payload, then closes the connection. This produces connection churn and read and write activity on both listeners.

The Management API exposes cluster membership through `/mgt/nodes/list`, topology through `/mgt/cluster/topology`, and node health through `/mgt/nodes/health`. Open **HTTP servers** to inspect completed requests on Payments, Catalog, and Shipping. In **TCP servers**, the Catalog and Shipping listeners have kind `application`. Watch their connection and byte counters alongside the cluster communication listeners. The end-to-end setup test verifies these listeners, their counters, and the bundled console assets.

**Queues** lists `demo.orders.inbox`, a 12-entry QueueCache, and `demo.orders.worker`, a single-slot QueueWorker. The EventBus node feeds sample orders from the inbox into the worker. Each job takes about 2.4 seconds. The second job and every fourth job after it fail deliberately. Waiting and running counts change as jobs move through the queue. Completed and failed counts accumulate while the demo runs.

**Consumers** lists the `demo.events.process` topic on the EventBus node. Recurring gateway dispatches generate deliveries. Order submissions also generate deliveries on the queue worker's add-entry topic. The end-to-end setup test verifies queue list and detail counters, plus consumer list and detail traffic.

### Compare nodes

1. Sign in and open **Overview**. Select a metric title to open its inventory, or expand its time range to read individual samples. The page refreshes every 20 seconds while visible. A partial queue count includes only stores that can be identified reliably.
2. In **Traffic focus**, select HTTP, EventBus or TCP. Compare **Rate** with **Interval totals**. TCP uses KiB/s and KiB. Check the averaging window beside each route before comparing rates.
3. Choose **Open Nodes**. Search or filter by application type and connection, then choose a health filter. Select **Attention first** to compare across roles. Each page holds up to 24 nodes. **Refresh list** updates membership. **Recheck health** requests fresh health and JVM readings.
4. Select **Quick view** to inspect a node's ID, health check time and JVM measurement time. Press Escape to return to its row. Select **Full details** or the node name to open its timeline. Use the return link or browser Back to restore the previous view, filters and selection. Reloading the page, opening a direct link or ending the session clears that return context.

## Stream socket acknowledgements

Open **Runtime → Stream** to inspect socket senders in the Management JVM. Set `APPROOK_DEMO_STREAM_TRAFFIC=true` before running `ManagementDemoLauncher` to exercise two real loopback transfers. The receiver verifies one 12,305-byte file and interrupts the other after reading 8,192 bytes. Its last acknowledged position is 4,096 bytes. The demo repeats both transfers with paced acknowledgements so in-flight parts are visible.

Each admitted link increments **Started**. It stays under **Awaiting ACK** until the sender accepts an acknowledgement or records a failure. **Acknowledged** includes final chain acknowledgements. **Failed** counts links that failed before the sender accepted an acknowledgement. All counters restart with the process.

**Transfer details** shows the source range, local write timestamp and peer outcome for recent parts. **Message flow** replays the observed phases of one part. **Activity timeline** combines file counts, declared size, acknowledged source bytes, part rates, and serialized socket write rate. The serialized write counter measures frame bytes passed to the socket on successful local writes. **Pause updates** stops polling. Timeline replay holds its observation until **Follow latest** is selected.

Administrators can read the same data using `GET /mgt/stream/transfers` when the API root is `/mgt`. Counters reset with the JVM. The endpoint retains 48 transfers, 24 parts per transfer, and up to ten minutes of 500 ms metric buckets. Transfer IDs are local to the JVM. Payloads, filenames, and target addresses are excluded. Separate sender JVMs keep independent counters.

## Traffic history

Open **Traffic**, then **History**. The reference cluster records real requests through Gateway, EventBus deliveries, and cluster TCP traffic. The first 1-minute bucket becomes available after it closes and Management collects it. Recent charts refresh automatically. **Pause updates** freezes the view and **Resume updates** returns to the rolling window. Enter UTC dates and select **Apply filters** for a fixed range, or select **Show recent** to follow new traffic again.

Each new run enables 1-minute, 15-minute, and 1-hour trends in `traffic-trends/` within the run directory. The trend store has a 64 MiB disk budget. The UTC daily and monthly unique-IP estimates use `gateway-unique-ip/` with a 16 MiB disk budget. The launcher creates a private 32-byte `gateway-unique-ip.key` for the Gateways in that run. A new run directory starts with fresh history. Passing a previous `management-user.wli` carries over the administrator.

Set `APPROOK_DEMO_TELEMETRY_CONFIG` to a versioned telemetry object to supply an explicit demo profile. That object replaces the demo defaults, and relative paths resolve in the new run directory. AppRook applications enable history through their own telemetry configuration.

## Queue and cache history

Open **Queues → demo.orders.inbox → Queue history** for waiting QueueCache records. Open **Caches → demo.orders.jobs → Cache history** for the order worker's backing cache. Select the eventbus reporting node and start with **5 s** buckets. Allow about 15 seconds after the Management URL is printed for several samples. The stock launcher uses the existing demo workload and a new infrastructure-history store in each run directory.

A QueueCache measures the current local depth or the depth at its ready primary. A replica does not supply a substitute depth. QueueWorker job statuses remain in live details because obtaining those counts would require examining job records. Map caches report node-local record counts with separate local, primary, replica, partition and unconfirmed-store placements. A ready primary can also report the number of pending replication operations including blocked operations. The charts show the counts from one reporting node. History contains the registered resource name and numeric measurements.

Applications enable the two families independently with `telemetryConfig.infrastructureHistory.queuesEnabled` and `cachesEnabled`. The source sample interval and resource limit are configurable, with the retry buffer, poll interval, tiers, retention and disk/series budgets under `storage`. Management holds the store directory. A bucket reports the sample-weighted average, peak, and most recent value and time. A missing sample appears as a gap. Reopening the same store preserves committed history and separates earlier node runtimes. [Example configuration](src/main/resources/examples/configs/telemetry-infrastructure-history-v1.json)

## Traffic performance

Open **Traffic → History → Performance** and choose a protocol and a reporting node. **HTTP** measures decoded requests through completion of the terminal response write at application and gateway listeners. HTTP 5xx responses count as errors, including a completed 504. Other completed responses enter the denominator, including 4xx. A connection that ends without a completed response remains visible in the listener's abort counter. The all-node chart can include both the gateway and backend observations for one client request.

**EventBus** measures the receiving consumer from handler entry to its first terminal reply attempt. A failed terminal reply, including a timeout returned by the consumer, counts as an error once. Deliveries without a terminal reply, requester timeouts and failures before consumer dispatch are outside this scope.

The error rate is the number of observed errors divided by eligible observations. p95 is the upper bound of a fixed histogram bin in milliseconds. Values above 64 seconds are marked as overflow. The server merges the histogram counts across finer buckets and selected nodes. A covered bucket without eligible operations has no error rate or percentile. Data missing from a contributing source can make an aggregate partial. **Last observation** is the completion time of the latest operation in that bucket.

The stock demo enables both protocols. Applications opt in independently using `telemetryConfig.performance.httpEnabled` and `eventBusEnabled`. The source retains up to `maxPendingBuckets` fine buckets, including the current one. The default is 32. Management retains up to `maxSeries` node-instance and protocol pairs, with a default of 128. Each pair has a fixed bin count. The independent `performance.storage` settings reuse the existing trend store policy for resolutions, retention, disk limits, polling and allowed lateness. A Management restart can reopen the same store. The stock demo uses 5 s, 15 s and 1 min buckets in `traffic-performance/` within its run directory. [Example configuration](src/main/resources/examples/configs/telemetry-performance-v1.json)

For a finite exercise, set `APPROOK_DEMO_PERFORMANCE_EXERCISE=true` and launch with a free base port and a new run directory. After startup the launcher sends 24 controlled Gateway → Orders → EventBus requests over 24 seconds. **HTTP → orders** and **EventBus → eventbus** show both results in the **5 s** view. Allow roughly 15 seconds after the Management URL is printed for closed buckets to appear. The flagged demo also accepts manual requests to `/api/orders/performance-lab?fail=true` and `?fail=false`.

## Node resource history

Open **Nodes** and select a node to see its timeline over 5 minutes, 15 minutes or 1 hour. The demo collects workload history when no one is signed in. After startup, allow about 30 seconds for buckets to close. **catalog** receives HTTP and TCP traffic, and **eventbus** receives consumer deliveries. Keep the same run active to build up a longer window. Create a "restart-catalog" or "restart-eventbus" file in that run directory to restart that demo node and verify the timeline across process IDs. To bring history into a fresh default-profile demo run, set APPROOK_DEMO_PRIOR_WORKLOAD_STORE to an offline copy of the old workload-history directory.

Open **Nodes**, select **orders** or **inventory**, and choose **Resource history**. The demo samples JVM process CPU and Java heap separately from CPU and RAM in the operating environment visible to the JVM. Start with the 5-second bucket size and allow about 30 seconds for startup and initial samples. **Pause updates** freezes the rolling chart. Apply a UTC range with a larger bucket size to inspect a longer period. Earlier process instances open as a fixed range. **Show recent** returns to the current process and follows new data.

The stock launcher uses the usual port and run-directory arguments. Its default profile samples every 3 seconds, polls every 1.5 seconds, and stores 5-second, 15-second, and 1-minute buckets for up to 6 hours, 1 day, and 7 days respectively, subject to the disk and series limits. The `node-resource-history/` directory belongs to that run. The administrator API uses `/mgt/nodes/resource-history?nodeId=…`. An optional range includes `fromMs`, exclusive `toMs` and `resolutionSeconds` with both endpoints on UTC bucket boundaries.

Applications opt in through `telemetryConfig.resourceHistory.enabled` and enable each group through `telemetryConfig.nodeResources`. Only Management needs a store directory. For a launcher override, supply the inner `telemetryConfig` object and include any other telemetry features you want in that profile. The example uses the demo resolutions. [Example configuration](src/main/resources/examples/configs/telemetry-resource-history-v1.json)

With no custom layers, the framework uses 1 minute for 48 hours, 15 minutes for 30 days, and 1 hour for 180 days. Reopening the same directory preserves committed readings with the same cluster name and layer layout. The source buffer retains up to 60 pending readings by default. Memory and the two CPU probes can each contribute a reading in one sampling interval. Earlier missing samples show as gaps. Bucket averages weight each available sample equally.

### JVM GC pauses

The stock profile also enables **JVM GC pauses** on the same Resource history page. AppRook applications opt in with `telemetryConfig.resourceHistory.gc.enabled`. They can enable GC history independently of the CPU, heap and RAM settings in `nodeResources`. The GC settings also accept `maxPendingSlices` (default 120) and `maxRecordingBytes` (default 8 MiB for the node's short JFR recording). The recorder retains up to 30 seconds subject to JFR's chunk rotation. GC shares the resource history resolutions, retention, disk and series limits. Each observed runtime uses three GC series.

Management groups top-level JFR pause events by their UTC completion time. The count, total milliseconds and longest pause exclude concurrent cycle time and nested phases. The UI shows zero for a fully observed bucket with no pauses. GC stream outages and expired or evicted source slices leave missing or partial coverage. A short source watermark allows JFR events to arrive before a second is marked observed. Later pause events can still revise retained buckets. If a late correction is evicted before collection, Management marks the affected interval incomplete when it receives the loss report.

For a controlled demonstration, set `APPROOK_DEMO_GC_EXERCISE=orders` before launching with a fresh run directory. The selected demo node requests five explicit collections three seconds apart. The setting also accepts `inventory`. Open **Nodes → orders → Resource history → JVM GC pauses** with **5 s** buckets. Allow about 25 seconds after launch and keep the recent range open. For the default workload, leave the setting unset.

## Telemetry Health

Open **Telemetry Health** after signing in, or call the administrator-only `/mgt/telemetry/health` endpoint. It shows collector writes, effective settings, node queue pressure and drop reasons, and the storage usage and budgets for the history stores. Queue counters reset with the producer process. A submitted batch records a local EventBus handoff. Collector writes are measured separately.

The optional `telemetryConfig.health` section accepts `pollIntervalMs` (default `5000`), `staleAfterMs` (default `20000`), and `maxNodes` (default `64`). Management retains recent departed observations only within its bounded inventory. The History view marks the trend intervals for which Management retained evidence of an uncommitted revision. Trend failure tracking is in memory and its counters reset on Management restart. History checkpoints retain successfully committed data across restarts when the same stores are reopened.

## Stop or run a smoke check

Stop the demo with **Ctrl+C** or create an empty file named `stop` in the printed run directory. The launcher stops its nodes and removes the unused setup code, sample Auth password, and TLS/signing key stores. The run directory retains the administrator verifier, per-node logs, public certificates, history stores, and private Gateway telemetry key.

Run one round of startup, traffic, and first-run page checks with an empty administrator repository, then shut down automatically:

```powershell
java -cp $exampleCp com.approok.examples.management.ManagementDemoLauncher --smoke
```

To test setup submission and authenticated diagnostics with an isolated test account, run `mvn -pl approok-examples -am -Dtest=ManagementDemoSetupIT -Dsurefire.failIfNoSpecifiedTests=false test`.

The launcher accepts an alternate base port and an optional new run-directory path. The parent of that directory must already exist. Choose an available loopback range from the base port through base plus `22`. The default nodes use HTTP and HTTPS offsets `0–5` and `7–9`, cluster communication offsets `10–16` and `18–20`, and application TCP offsets `21–22`. Set `APPROOK_DEMO_SECOND_GATEWAY=true` to add a second gateway at offsets `6` and `17`.

```powershell
java -cp $exampleCp com.approok.examples.management.ManagementDemoLauncher --smoke 19700
```

To keep the Management administrator when restarting the demo, pass the previous run's `management-user.wli` after the new run directory. The new run generates fresh loopback certificates and opens at sign-in with the same administrator credentials.

```powershell
java -cp $exampleCp com.approok.examples.management.ManagementDemoLauncher 19600 target/management-next target/management-previous/management-user.wli
```
