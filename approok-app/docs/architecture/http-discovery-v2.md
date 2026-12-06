# HTTP Discovery V2 (HttpDiscoveryV2) — Join/Left/Mesh + Topology Flow

This note documents how **HTTP Discovery V2** works in the current codebase: how nodes join, how the comm-socket **mesh** is built, how *node left* is detected, and how topology-change events propagate into caching and the event bus.

---

## Key concepts (what the terms mean in this codebase)

- **Discovery server (HTTP)**: a single node that exposes HTTP endpoints to coordinate cluster membership and join ordering.
- **Join token / join queue**: discovery-server-only mechanism to handle joiners *one at a time*.
- **Mesh (comm-socket mesh)**: the joining node opens TCP communication sockets to all known members, one by one.
- **Comm socket**: the TCP socket used by `CommunicationSpi` for inter-node messaging.
- **Topology change event**: `TopologyChangeEventType` (`NODE_JOINED`, `NODE_LEFT`, `NODE_RECONNECTED`) propagated through the cluster.

---

## Main classes and files

### HTTP Discovery V2 (approok-web)

- `approok-web/src/main/java/com/approok/web/http/discoveryV2/HttpDiscoveryV2.java`
  - discovery server start/client start
  - join token queue
  - mesh status processing
  - join broadcast to existing nodes
  - leave behavior (`leaveNode`)

- `approok-web/src/main/java/com/approok/web/http/discoveryV2/HttpDiscoveryControllersV2.java`
  - HTTP endpoints: `discoveryRequest`, `joinRequest`, `joinStatus`

- `approok-web/src/main/java/com/approok/web/http/discoveryV2/HttpDiscoveryClientV2.java`
  - HTTP client for discovery request/join/joinStatus polling

- `approok-web/src/main/java/com/approok/web/http/discoveryV2/HttpDiscoveryMesh.java`
  - joining node builds comm mesh (opens sockets to all members)
  - sends mesh status updates to discovery via TCP

### Cluster + communication (approok-core)

- `approok-core/src/main/java/com/approok/core/cluster/Cluster.java`
  - wires `TopologyChangeHandler`
  - hooks `CommunicationSpi.onClientClosed` and calls `leaveClosedNodes`
  - central `topologyChanged(...)` fan-out to caching and event bus

- `approok-core/src/main/java/com/approok/core/socket/spi/CommunicationSpi.java`
  - comm TCP server
  - tracks comm clients in `commClients`
  - emits `onClientClosed` callback

- `approok-core/src/main/java/com/approok/core/socket/spi/ComMessageHandler.java`
  - handles comm message codes
  - triggers `NODE_RECONNECTED` on `TCP_COM_RECONNECT_INFO`

### Caching + EventBus (approok-core)

- `approok-core/src/main/java/com/approok/cache/Caching.java`
  - caching topology handler: rebalance on join, primary change on left

- `approok-core/src/main/java/com/approok/core/eventbus/EventBus.java`
  - `EventBusComMessageHandler.nodeLeft(...)` unregisters remote consumers when running on discovery server

---

## Boot and discovery-server selection

`HttpDiscoveryV2.start(...)` behaves as follows:

1. If the node *can* run a discovery server (HTTP server config exists):
   - It first probes the configured discovery URL via HTTP `discoveryRequest`.
   - If another discovery server responds, it switches to **client mode**.
   - If probe fails, it starts its own HTTP server and becomes the **active discovery server**.

2. If the node cannot run a server (no server config), it always runs as a client.

---

## Join + mesh (happy path)

### Step 1 — Joiner contacts discovery server (HTTP)

The joining node:

1. Calls `POST discoveryRequest` (connectivity + clusterName check).
2. Calls `POST joinRequest` with a *join entry* describing itself.
3. Receives `{ token: ... }` (and sometimes `{ members: [...] }` immediately).

If `members` is not returned immediately, the joiner calls `POST joinStatus` until a `result` list is available. A coordinator that supports long polling adds `joinStatusWaitMillis` to a pending `joinRequest` response. The joiner may send `{"token":"…","waitMillis":2000}` using `Connection: close`. The maximum hold is 2,000 ms.

The coordinator holds at most one request per pending token and replies when it activates the token or the HTTP hold expires. A held response includes `waited: true`. A timed-out hold may still return `pending`. Clients count time already spent waiting toward the next polling interval. Closing the HTTP connection cancels the hold. Token expiry and coordinator shutdown also clear the waiter.

A client that sees no capability uses the original one-second polling interval. A status request without `waitMillis`, or on a persistent HTTP connection, returns the current status immediately. The existing response codes, token lifetime, and single active join rule still apply.

### Step 2 — Discovery server enqueues join (single active joiner)

The discovery server:

- Creates a **token** and enqueues it.
- Activates one queued join at a time. The active timeout starts when the node can begin its TCP mesh. The default is 60 seconds and the coordinator can set `joinTimeoutMillis` in `httpDiscoveryServerConfig`.
- Removes the token and provisional membership when the deadline expires, closes coordinator sockets associated with the attempt or waiting for its first mesh status, clears the node's consumer registrations and activates the next queued join.

### Step 3 — Joiner builds the comm mesh

`HttpDiscoveryMesh` parses the returned `members` list and opens a comm socket to each node:

- Preferred order: connect to the discovery node first (if it has `isHttpDiscoveryServer=true`).
- For each target node:
  - `HttpDiscoveryV2.createComSocket(target.comAddress)` opens a TCP connection.
  - A handshake message `TCP_CLUSTER_NODE_COM_SOCKET_CREATED` is sent.
  - Peer sockets are registered after the handshake. The coordinator registers its socket after the first mesh status with the current join token.

On each link attempt the joiner sends progress to discovery via a TCP message:

- Message code: `TCP_DISCOVERY_MESH_STATUS`
- Payload fields: `token`, `nodeId`, `total`, `success`, `fail`, `lastTargetNodeId`, `lastStatus`, `error`, `done`

### Step 4 — Discovery finalizes and returns membership list

When discovery receives `done=true` in `processMeshStatus(...)`:

- It updates the given token status to `status=done`.
- It attaches a join result list: `result = generateJoinRequest()`.
- It cancels the active timeout and activates the next queued join.

**Important:** On mesh completion, discovery also broadcasts the joining node to existing nodes (see next section).

---

## Keeping existing nodes in sync (join broadcast)

Problem this solves: even if a joiner registers on discovery and meshes successfully, already-running nodes may not automatically update their local `cluster.nodes` map.

Solution: after mesh completion, the discovery server runs:

- `broadcastJoinToExistingNodes(joiningNodeId)`

This sends to each existing non-discovery node a TCP message:

- Code: `TCP_CLUSTER_JOIN_REQUEST`
- Payload: the joiner’s single-node definition (`generateJoinEntry(joiner)`).

Receivers handle this in `HttpDiscoveryV2.processJoinRequest(...)`:

- Upsert joiner into `cluster().getNodes()` (idempotent)
- Emit `topologyChanged(NODE_JOINED, joiner)` when it’s a new node

---

## Node left: how it’s detected (socket close → leave)

In HTTP Discovery V2, a full HTTP heartbeat/left endpoint set is not wired yet. Instead, *node left* is primarily detected via comm-socket closure.

### The chain

1. A comm socket closes in the communication layer:
   - `TCPServer.onClientClosed(...)` inside `CommunicationSpi`

2. `CommunicationSpi` triggers the callback:
   - `CommunicationSpi.onClientClosed().handle(closedSocket)`

3. `Cluster.start(...)` wires this callback to:
   - `Cluster.leaveClosedNodes(closedSocket)`

4. `Cluster.leaveClosedNodes(...)` tries to map the closed socket back to a nodeId via:
   - `CommunicationSpi.commClients` (nodeId → socket)

5. If mapped successfully:
   - `cluster.getDiscoverySpi().leaveNode(clusterNode)` is called

6. Under HTTP discovery, that ends up in:
   - `HttpDiscoveryV2.leaveNode(...)`

### `HttpDiscoveryV2.leaveNode(...)` behavior

- Removes the node from `commClients` and closes the socket (best-effort)
- Removes the node from `cluster.nodes`
- Emits `topologyChanged(NODE_LEFT, node)`
- If the leaving node is the discovery server, initiates failover/reconnect behavior

---

## Topology-change propagation (Cluster as the hub)

### Who calls `topologyChanged(...)`?

Multiple layers call `cluster().getTopologyChangeHandler().topologyChanged(...)`, for example:

- During mesh building: joiner emits `NODE_JOINED` when it creates outgoing comm sockets.
- Discovery server emits `NODE_JOINED` once mesh completion is observed.
- `HttpDiscoveryV2.leaveNode(...)` emits `NODE_LEFT`.
- `ComMessageHandler` emits `NODE_RECONNECTED` on `TCP_COM_RECONNECT_INFO`.

### What happens inside `Cluster.topologyChanged(...)`?

`Cluster.start(...)` sets the handler so all calls go to `Cluster.topologyChanged(eventType,node)`.

The fan-out order:

1. **Caching** always receives the event first:
   - `Caching.topologyChangeHandler` actions
     - `NODE_JOINED` → `rebalanceCaches(node)`
     - `NODE_LEFT` → `changePrimaryNode(node)`
     - `NODE_RECONNECTED` → `reSyncNode(node)`
   - also runs a readiness barrier check: `notifyCommSocketsReadyIfNeeded()`

2. **Cluster internal switch**:
   - `NODE_JOINED` → upserts the node into `cluster.nodes`
   - `NODE_LEFT` → calls `EventBusComMessageHandler.nodeLeft(node)`

3. **EventBus node-left cleanup**:
   - if current node is the discovery server (`isHttpDiscoveryServer=true`)
   - unregisters remote node consumers from the discovery’s registry

---

## Notes / gotchas

- The `Cluster.leaveClosedNodes(...)` mapping depends on `CommunicationSpi.commClients` being correctly populated.
  - It's populated on the inbound handshake (`TCP_CLUSTER_NODE_COM_SOCKET_CREATED`) and during mesh (outbound).

- **`commClients` vs `ClusterNode.comSocket` inconsistency (fixed 2026-02-24):**
  - Inbound sockets (e.g. joiner → discovery) are registered in `commClients` via `processMeshStatus`, but
    `ClusterNode.comSocket` may lag behind (null or stale closed socket from before a discovery restart).
  - `CommunicationSpi.send()` now falls back to `commClients` when `targetNode.getComSocket()` is null or shut down,
    and updates the node's `comSocket` field in place. This prevents spurious "No comSocket" errors during
    `broadcastJoinToExistingNodes` when the inbound socket is registered but the node object isn't yet updated.
  - `processMeshStatus` also replaces stale/closed sockets in both `commClients` and `ClusterNode.comSocket`
    (previously only set when `comSocket == null`, now also replaces shut-down sockets).

- In HTTP Discovery V2, cache synchronization is deferred until mesh completion (see `HttpDiscoveryV2.joinAndMesh` flow).

---

## Suggested next docs

- “How comm sockets are established + handshake codes” (CommunicationSpi + message codes)
- “EventBus registry service: how consumers are registered/unregistered under HTTP discovery”
- “Failover: what happens when the discovery node leaves”
