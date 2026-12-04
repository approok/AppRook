# Node maintenance impact preview

The Nodes detail view requests a read-only snapshot for the selected runtime node. It shows the resources associated with that node and the alternatives that Management can actually observe. Refresh makes a new observation. The result is a point-in-time estimate of impact, with no changes to cluster members, routing, job state or replication.

`GET /mgt/nodes/maintenance-impact?nodeId=<runtime-node-id>` uses Management administrator authentication. Get the runtime ID from `GET /mgt/nodes/list`. A missing or empty ID returns 400. An ID outside the membership captured for the request returns 404. Complete and partial results return 200 with `Cache-Control: no-store`. A busy or unavailable inspection returns 503.

The response contains `nodeId`, `queriedAt`, `partial`, `issues` and four resource arrays. `queriedAt` marks the start of the request in epoch milliseconds. An issue identifies its `section`, `nodeId`, `reason` and nullable `observedAt` in epoch milliseconds.

| Area | How to read the result |
| --- | --- |
| `gatewayRoutes` | Each gateway reports its own catalog version, `catalogObservedAt`, observation status and `routes`. A route row identifies `method`, `path` and exact or prefix `match`. A null method covers methods outside `excludedMethods`. Prefix rows cover paths where that prefix currently wins. `remainingReadyNodeIds` excludes the selected runtime and follows the gateway's observed routing eligibility. `probeEligibleNodeIds` reports recovery candidates separately. An unavailable gateway leaves its route view unknown. |
| `consumers` | A topic row reports `scope` as `local` or `cluster`. For the cluster scope, compare `activeAlternativeNodeIds` and `clusterReachableAlternativeNodeIds`. The reachable list reflects Management's observed path. Several bindings on one runtime contribute one alternative. `alternativeNodes` gives each node's observation time, registration count and communication state. |
| `queues` | Report role, source node and observed waiting or running work. Worker identity belongs to the worker runtime, while `loadId` identifies the backing-store load. Shared waiting and running counts are shown once per load, with the measurement time in `loadObservedAt`. Related worker rows can refer to the same `loadId`. Unavailable load remains unknown. |
| `caches` | Show observed store and primary roles, primary state and term, observed remaining stores, and replication state. Read `replication.pendingEntries` and `replication.blockedEntries` as outbox counts. Replica equality needs independent evidence. |

An incomplete observation carries its source, reason and time. Use the last successful observation time when known, otherwise use the query time. Treat the remaining count as unknown when an unanswered source could change it.

Each request inspects up to 24 members, including up to 8 gateways. Each resource section returns at most 128 rows. Inspections batch up to four member requests per section and allow two concurrent HTTP requests. A bounded or incomplete result is marked partial.

## Verification scenarios

- One cluster consumer becomes two on distinct runtime nodes. Refresh updates the known alternate count. A duplicate binding on the same node leaves that count unchanged.
- A route has a last ready target and then an additional ready target. The change appears in the gateway that observed it. An unavailable gateway remains unknown.
- A known member fails to reply. The preview reports which observation is missing and when the request was made.
- Two workers observe the same backing store. Waiting depth is counted once. Running work remains associated with the observed worker.
- A cache replica or primary view is unavailable. The preview reports the observed roles and uncertainty in replication state.
