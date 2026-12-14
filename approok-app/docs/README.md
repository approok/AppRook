# AppRook App Docs

- [HTTP Discovery V2](architecture/http-discovery-v2.md): join/left/mesh and topology flow.
- [EventBus consumer registry](architecture/eventbus-consumer-registry-httpdiscoveryv2.md): register/unregister and discovery-server routing.

## Runtime configuration

Use `appRookConfig` for runtime settings in an application JSON profile and `application` for settings owned by your application.

```json
{
  "name": "orders",
  "type": "EventBusApp",
  "appRookConfig": { "contextThreadCount": 1, "workerThreadCount": 1 },
  "eventBusConfig": {}
}
```

The launcher checks `appRookConfig`, `AppRookConfig`, `wiLabsConfig`, and `WiLabsConfig` in that order for ordinary runtime settings. It reports startup failure if the first present section is invalid and uses framework defaults if all four are omitted. Explicit `securityProfile` settings across the sections must agree with each other and with `APPROOK_SECURITY_PROFILE` when set. The default is Production. [Security profile selection and migration](../../docs/developer/configs/startup.md#select-a-security-profile)

For Java startup, create an `AppRookConfig` with `AppRookConfig.defaultConfig()` or `AppRookConfig.of(JsonObject)` and pass it to an application constructor or `ApplicationBuilder.setAppRookConfig`. Existing applications with a public `(String, WiLabsConfig)` constructor can still use the builder. The builder also supports a public `(String, AppRookConfig)` constructor and selects the overload matching its configuration when both exist.

## Management console

The AppRook Management console is bundled in `approok-app`. Launch a `ManagementApp` and open `/ui/` under the listener's `endPointConfig.rootPath`, for example `https://127.0.0.1:9990/mgt/ui/` if those are the configured host, port and root. When the administrator file is missing, use the one-time code from the path printed at startup to create the first administrator in the console. For terminal setup, run `ManagementAdminSetup`.

See the [Management local administrator migration plan](../../docs/management-local-admin-migration.md) for existing HTTP or token-based deployments.

## Management UI/UX contract

- Use the compact Management shell on authenticated pages. Keep the page banner 16 px below the header and allow the header to wrap on small screens. Desktop navigation can collapse to icons with labels on focus. On mobile, Escape returns focus to Menu and selecting a page moves focus to the main content.
- Use Space Grotesk for headings and controls, and Space Mono for measurements, times and identifiers. Both families ship with the console. Mark problems with text and symbols as well as color. Use the same palette for charts and legends. Changing themes must redraw paused charts without fetching samples or changing the time range.
- Overview and Nodes use compact headings to keep readings in view. Other top-level views use the Atlas Ring banner with a 154 px baseline height. Place the page title and a short description on the left and the decorative topology artwork on the right. Hide the artwork from assistive technology.
- Place the page action bar 12 px below the banner and before the content, with a 52 px baseline height. Put the last successful observation and any inventory count on the left when available. Put navigation and secondary actions before the primary action. Use one filled primary button for refresh or retry and outlined buttons for secondary actions. A refresh keeps its busy label and disabled state until the request completes. On narrow screens, move observation context above the wrapping actions and provide 44 px touch targets.
- Use the same action bar for detail actions when a view has its own controls. Keep filters and form submissions within the sections they affect. The Traffic action bar holds the Live and History controls.
- Overview shows gateway requests per second, waiting and running jobs by distinct queue store, and open application TCP connections. The six highest-priority nodes appear before the topology and traffic history. Open a chart's time range to inspect values. Local series keep up to 90 readings across 30 minutes while the view stays open. A receipt time identifies a reading without a source timestamp.
- Traffic focus separates rolling rates from interval totals. Routes retain their own windows. A mixed or unknown window suppresses the combined rate. Provisional intervals can change. Partial coverage includes intervals affected by a reporter that has left the cluster.
- Nodes groups members by role. Connection and health are independent. A disconnected member needs attention even if the last check succeeded. The JVM heap percentage uses the maximum heap. Only a newer JVM measurement advances its trend.
- Keep the existing live readings visible during a refresh. Label stale or partial observations, show missing values as unavailable, and reserve zero for an observed zero. Preserve visible keyboard focus, route navigation and meaningful status announcements.
- Sign-in and authenticated pages share a theme selector. The default, **System**, follows the operating system. **Light** or **Dark** stores only `light` or `dark` under `approok.management.theme.v1` in local storage. The preference belongs to the browser profile and origin, including the port, and survives sign-out. **System** removes that key. If saving fails, the page applies the selection and reports that it is temporary.
- First-administrator setup retains its light theme and original typography. Keep its primary action and the sign-in action inside their respective forms. Deploy the app and Management modules together so the console and its required assets match.

## Cluster and node API

Prefix all routes with the listener's `endPointConfig.rootPath`. Send the local administrator's HTTP Basic authorization header over HTTPS. Successful responses use JSON and `Cache-Control: no-store`.

| Request | Successful response |
| --- | --- |
| `GET /cluster/topology` | `{ observedAt, clusterName, mode, discoveryType, localNodeId, nodes, links }` |
| `GET /nodes/list` | `{ observedAt, nodes }` |
| `GET /nodes/detail?nodeId=<id>` | `{ observedAt, node, health }`, including a fresh probe of that node |
| `GET /nodes/health` | `{ observedAt, partial, nodes }`, with a health result for every observed member |
| `GET /nodes/health?nodeId=<id>` | The same response with a fresh result for the selected node |
| `GET /nodes/healthCheck` | Legacy JSON array of health results |

- **Topology.** `mode` is `clustered` or `standalone`. `discoveryType` is `HTTP` or `TCP` when clustered and null when standalone. Each link has `fromNodeId`, `toNodeId` and `state` (`connected` or `disconnected`). Links represent communication observed from the management node.
- **Node summary.** Each node has `nodeId`, `name`, `role`, `local`, `addresses`, `httpDiscoveryServer`, `discoveryAddress`, `communicationAddress`, `communication` (`local`, `connected` or `disconnected`) and `httpEndpoint`. Advertised addresses are null, `{ host, port }` or `{ path }`. An advertised HTTP endpoint is `{ host, port, rootPath, tls }` or null.
- **Node health.** Each result contains `nodeId`, `status`, `checkedAt`, `elapsedMs` and `runtime`. The runtime contains `nodeId`, `observedAt`, `uptimeMs`, `javaVersion`, `osName`, `osArch`, `availableProcessors` and `hostName` when the node replies. Runtime is null for `timeout` and `unavailable`. A healthy result has status `healthy`. Time fields are Unix epoch milliseconds except elapsed time and uptime, which are durations in milliseconds.
- **Partial results.** Each probe has a two-second deadline. `GET /nodes/health` returns HTTP 200 with `partial: true` if any requested node has timed out or is unavailable. Both health routes include successful results alongside failed probes. A known node's detail stays available even when its probe fails. Missing or blank required IDs return 400 (`nodeId_required`). Unknown IDs return 404 (`node_not_found`). Missing or invalid credentials return 401.

Remote health requires an AppRook build with the node health consumer on each peer. Each peer's EventBus access rules must allow the management node's name.

## Node workload history

Management records consumer deliveries, HTTP requests and TCP listener throughput while `telemetryConfig.resourceHistory.enabled` is set. History is written independently of the console under the resource history directory's `workload-history` subdirectory. It has a separate disk budget of `resourceHistory.maxDiskBytes`. Built-in buckets are 15 seconds, 1 minute and 5 minutes, retained for up to 90 minutes, 6 hours and 24 hours respectively, subject to storage limits.

- `GET /nodes/workload-history` reports `enabled`, `maxQueryBuckets` and the available `tiers`. The route requires the same HTTPS and administrator authentication as other node routes.
- Supply `nodeId`, `fromMs`, `toMs` and `resolutionSeconds` to read stored rates. Align both endpoints to UTC bucket boundaries. `toMs` is exclusive. Add `kind` (`CONSUMERS`, `HTTP` or `TCP`) and `key` (exact topic or opaque listener ID) together to include one resource's series.
- Each bucket has `fromMs`, `toMs`, `rates` by kind and optional `resource`. Each rate has `value`, `samples` and `partial`. Missing measurements use null, and measured idle intervals use zero. The unit is deliveries/s, requests/s or KiB/s respectively. HTTP and consumer rates average the sampled 60-second rates. TCP uses read and written byte counter deltas. The selected live node includes earlier runtime IDs recorded under the same node name and advertised cluster communication endpoint. Standalone history uses the application name. Concurrent nodes sharing an identity remain scoped to their runtime IDs. Earlier measurements carry the bucket flag `previousInstance`. The response carries `currentNodeId` when the identity resolves to one active runtime, so existing node links can follow a restart. An optional `historyKey` from the workload inventory includes previous HTTP or TCP listener attempts with the same configured endpoint, kind, TLS setting and HTTP root path. Listeners on dynamically assigned ports retain their runtime-specific history.

## Cache read API

The same HTTPS listener, root path, and local administrator HTTP Basic credentials apply. Use the returned cache `id` as an opaque string and URL-encode it in query parameters.

| Request | Successful response |
| --- | --- |
| `GET /caches/list` | `{ observedAt, partial, unobservedNodes, caches }` |
| `GET /caches/detail?id=<id>` | `{ observedAt, partial, unobservedNodes, cache }`. The cache includes a `nodes` array. |

- **Inventory.** Each cache summary contains `id`, `name`, `mode` (`LOCAL`, `REPLICATED` or `PARTITIONED`), `scope` (`node` or `cluster`), `primaryNodeId`, `primaryTerm`, `primaryState`, `storeNodeIds`, `measuredStoreNodes` and `replication`. Caches with the same local name on different nodes have separate IDs. The inventory includes map caches. Queue caches belong to the queue domain.
- **Placement.** `storeNodeIds` are currently eligible stores reported by the sampled members. `measuredStoreNodes` is the number reporting a count. The primary can be outside the store group. Primary state is `ready`, `not_ready`, `unavailable`, `unknown` or `conflict`. `primaryTerm` is the highest observed distributed term. Zero indicates there is no durable handoff term and null identifies a node-scoped cache.
- **Replication.** The cache-level `replication` object contains `state`, `pendingEntries` and `blockedEntries`. Counts come from the observed primary's outbox and can be null. Blocked entries are included in pending entries. States are `not_applicable` for node-scoped caches, `blocked` when the primary has blocked deliveries, `degraded` when primary readiness or store counts are incomplete, `pending` when deliveries are outstanding, and `idle` when the observed primary outbox is empty. An empty outbox does not compare replica contents.
- **Per-node detail.** Each row has `nodeId`, `primary`, `store`, `status`, `observedAt`, `entryCount`, `durable`, `pendingEntries` and `blockedEntries`. Status is `ok`, `timeout`, `unavailable`, `not_present` or `not_member`. A measured empty store reports zero. Counts for non-stores and unobserved stores are null. Do not add counts across replicas to calculate a logical cache size. API responses contain counts and metadata only.
- **Partial results.** Each node report has a two-second deadline. `partial` indicates a missing node report; `unobservedNodes` lists its `nodeId` and status. Known results remain available with HTTP 200. If a requested cache is unseen and a report is missing, detail returns 503 with `cache_observation_incomplete`. A complete observation of an unknown cache returns 404 with `cache_not_found`. A missing or invalid ID returns 400 with `invalid_cache_id`. Time fields are Unix epoch milliseconds.

Peer diagnostics require a build containing the cache inspection consumer and EventBus access for the management node.

## Queue read API

Use the management HTTPS listener, its configured root path, and HTTP Basic credentials. Send the opaque `id` from the list as a URL-encoded query value. Successful responses use JSON and `Cache-Control: no-store`.

| Request | Successful response |
| --- | --- |
| `GET /queues/list` | `{ observedAt, partial, unobservedNodes, queues }` |
| `GET /queues/detail?id=<id>` | `{ observedAt, partial, unobservedNodes, queue }` |

Both kinds expose `id`, `kind`, `name`, `mode`, `scope`, `observedAt`, `depth`, `depthSourceNodeId`, `loadStatus`, `capacity`, `parallelism`, `waiting`, `running`, `completed` and `failed`. `kind` is `QueueCache` or `QueueWorker`; `loadStatus` is `ok` or `unavailable`. Times are Unix epoch milliseconds.

- **QueueCache.** `depth` and `waiting` both represent queued entries at one store. The primary is preferred when it can supply a count. Capacity is a configured limit, with null for an unlimited queue. The response also carries `overflowPolicy`, `primaryNodeId`, and `storeNodeIds`. `parallelism`, `running`, `completed`, and `failed` are null. Detail includes `nodes[]` with `nodeId`, `store`, `status`, `depth`, and `observedAt`. Node status is `ok`, `timeout`, `unavailable`, `not_present`, or `not_member`. Replica depths are separate measurements.
- **QueueWorker.** Each worker is a node-scoped instance, identified by `nodeId`. The response also carries `backingCacheName`, configured `parallelism`, `pollIntervalMs` and `executionTimeoutMs`. Queue capacity is null. The backing store supplies waiting (`NEW`) and running (`IN_PROCESS`) counts, whose sum is `depth`. The source store can differ from the worker's node. Completed and failed are runtime counters that reset when the worker's backing wrapper is recreated. Completed includes released jobs. Workers are observable whether or not periodic metrics are enabled.
- **Missing measurements.** Zero denotes a measured empty store. Missing load is null, and a worker still reports its local completed and failed counters. A missing node report sets `partial: true` and adds `{nodeId, status}` to `unobservedNodes`. Known resources still return 200. Detail returns 503 (`queue_observation_incomplete`) when the resource is unseen and a necessary report is missing, 404 (`queue_not_found`) for a complete lookup without a match, and 400 (`invalid_queue_id`) for an invalid or missing ID. Missing or invalid credentials return 401.

Peer reporting requires an AppRook Core build with the queue inspection consumer and EventBus access for the management node.

## EventBus consumer read API

Use the management HTTPS listener, its configured root path, and HTTP Basic credentials. URL-encode the exact topic for detail requests. Successful responses use JSON and `Cache-Control: no-store`.

| Request | Successful response |
| --- | --- |
| `GET /consumers/list` | `{ observedAt, partial, unobservedNodes, consumers }`, with one row per topic |
| `GET /consumers/detail?topic=<topic>` | `{ observedAt, partial, unobservedNodes, consumer }`. The topic includes a `nodes` array. |

- **Topic and registration.** Each topic has `topic`, `status`, `nodeIds`, `activeNodeCount`, `registrationCount` and `metrics`. Status is `active` for confirmed bindings, `partial` when there are confirmed and unobserved advertised bindings, or `unavailable` when only advertised bindings are available. Detail rows carry `nodeId`, `name`, `status` (`active`, `timeout` or `unavailable`), `observedAt`, `metrics` and `registrations[]`. Confirmed registrations carry `consumerId`, `registeredAt` and `metrics`. Times are Unix epoch milliseconds.
- **Traffic.** `receivedMessages` counts handler deliveries for requests and publications. `processedMessages` includes handler returns and throws; `inFlightHandlers` counts handler invocations that have yet to finish. `messagesPerSecond` divides `messagesInWindow` by `rateWindowSeconds` (60, measured in one-second buckets). The rate includes internal topics when sampled. `errorCount` counts each delivery at most once if the handler throws or the consumer signals a failed reply, including an asynchronous reply. Sender-side timeout, authorization and transport errors are outside this count.
- **Timing.** `avgProcessingMs` and `maxProcessingMs` measure the synchronous handler invocation. `replyCount` and `avgReplyMs` measure attempts to send a terminal reply from dispatch, including asynchronous work before the reply. A one-way delivery can have handler timing without a reply sample. A duration is null before any samples. Lifetime totals are based on active registrations, reset when a registration is recreated, and include only live observations in partial results.
- **Partial results.** Each member has a two-second deadline. `partial` indicates missing peer reports and `unobservedNodes` provides `{nodeId,status}`. HTTP Discovery advertisements can retain an unobserved member's topic binding with null metrics. A member that replies without the binding supersedes its advertisement. Known topics return HTTP 200. Detail returns 503 (`consumer_observation_incomplete`) for an unseen topic with missing reports, 404 (`consumer_not_found`) for an unseen topic with complete reports, or 400 (`topic_required`) for an omitted topic. Missing or invalid credentials return 401.

Remote metrics require an AppRook Core build with the consumer inspection topic and EventBus access for the management node.

## TCP server read API

Use the management HTTPS listener, its configured root path, and local administrator HTTP Basic credentials. URL-encode the opaque listener `id` returned by the list. Responses use JSON and `Cache-Control: no-store`.

| Request | Successful response |
| --- | --- |
| `GET /tcp-servers/list` | `{ observedAt, partial, unobservedNodes, servers }`, with one row per listener bind attempt |
| `GET /tcp-servers/detail?id=<id>` | `{ observedAt, partial, unobservedNodes, server }`, sampled from the owning node |

- **Listener.** Each row has `id`, `listenerId`, `nodeId`, `nodeName`, `kind` (`application`, `cluster_communication`, `cluster_discovery`), `state` (`binding`, `listening`, `stopping`, `stopped`, `failed`), and `tls`. Address objects contain `host`, `port` and `path`, with unused fields null. `configuredAddress` captures the bind request and `boundAddress` holds the actual address after a successful bind, including the resolved ephemeral port. `address` falls back to the configured address until the bind succeeds. `observedAt`, `startedAt`, and `endedAt` are Unix epoch milliseconds. Start and end are null until the corresponding event. Each runtime retains its last 64 stopped or failed attempts.
- **Connections.** `activeConnections` counts currently open accepted sockets, including sockets in TLS negotiation. `openedConnections` and `closedConnections` are lifetime counts for the bind attempt. `opensPerSecond` and `closesPerSecond` divide `opensInWindow` and `closesInWindow` by `rateWindowSeconds` (60, measured in one-second buckets).
- **Transport bytes and errors.** `bytesRead` and `bytesWritten` count bytes received and successfully written by Netty at the TCP transport layer, including AppRook framing and encrypted TLS records when enabled. `errorCount` sums the event counts in `errors`, whose fields are `bind`, `tlsHandshake`, `channel`, `message`, and `write`. Counters are local to the bind attempt and reset with a new attempt.
- **Partial results.** Each node report has a two-second deadline. List returns 200 with available rows even if a node fails to respond. `partial` is true and `unobservedNodes` includes `{nodeId,status}` for each failed report, with status `timeout` or `unavailable`. Detail returns 503 (`tcp_server_observation_incomplete`) when the owning node cannot report, 404 (`tcp_server_not_found`) when the listener or its node is absent, and 400 (`invalid_tcp_server_id`) for an invalid or missing ID. Missing or invalid credentials return 401.

Peer reporting requires an AppRook Core build with the TCP inspection consumer and EventBus access for the management node.

## HTTP server read API

Use the management HTTPS listener, its configured root path, and local administrator HTTP Basic credentials. URL-encode the opaque listener `id` returned by the list. Responses use JSON and `Cache-Control: no-store`.

| Request | Successful response |
| --- | --- |
| `GET /http-servers/list` | `{ observedAt, partial, unobservedNodes, servers }`, with one row per listener bind attempt |
| `GET /http-servers/detail?id=<id>` | `{ observedAt, partial, unobservedNodes, server }`, sampled from the owning node |

- **Listener.** Both responses use the same listener fields. Each row has `id`, `listenerId`, `nodeId`, `nodeName`, `kind` (`application`, `gateway`, `cluster_discovery`), `state` (`binding`, `listening`, `stopping`, `stopped`, `failed`), `tls` and `rootPath`. The address objects contain `host`, `port` and `path`, with unused fields null. `address` uses `boundAddress` when available and falls back to `configuredAddress`. An ephemeral listener reports its actual port in `boundAddress`. `observedAt`, `startedAt`, and `endedAt` use Unix epoch milliseconds. Start and end remain null until the corresponding event. Each runtime retains its last 64 stopped or failed attempts.
- **Requests.** `requests` counts decoded request headers, including management, discovery and gateway traffic on those listeners. `completedRequests`, `abortedRequests` and `inFlightRequests` report the outcome counts. `requestsPerSecond` divides `requestsInWindow` by `rateWindowSeconds` (60, measured in one-second buckets). Lifetime counters reset with each bind.
- **Responses and errors.** `statusCodes` is an object indexed by the decimal status code of each written terminal response, for example `{"200":27,"404":3}`. Interim responses such as 100 Continue are skipped. An HTTP 101 protocol switch counts as a terminal response. `clientErrorResponses` counts 4xx and `serverErrorResponses` counts 5xx. `errorCount` is 5xx plus `abortedRequests`, which includes a disconnect or write failure before the final response is written. The separate `bindErrors` counter reports failure to bind. `avgResponseMs` and `maxResponseMs` measure from decoded request headers to the successful final write, including streaming. Both are null before the first completed response.
- **Partial results.** Each node report has a two-second deadline. List returns 200 with available rows and `partial: true` when any node is unobserved. `unobservedNodes` lists `{nodeId,status}` with `timeout` or `unavailable`. Detail returns 503 (`http_server_observation_incomplete`) when the owning node cannot report, 404 (`http_server_not_found`) when the listener or its node is absent, and 400 (`invalid_http_server_id`) for an invalid or missing ID. Missing or invalid credentials return 401.

Peer reporting requires a build with the HTTP inspection consumer and EventBus access for the management node.

Keep documentation in English, concise and grounded in the relevant classes/files. Add module notes or runbooks when the work needs them.
