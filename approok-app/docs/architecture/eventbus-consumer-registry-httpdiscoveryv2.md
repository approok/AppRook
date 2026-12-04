# EventBus Consumer Registry (HTTP Discovery V2)

This note documents how **EventBus consumer registration** works in a clustered deployment, and how it ties into **HTTP Discovery V2** (the discovery server keeps the registry used for routing requests).

> Scope: codebase state observed on 2026-02-25.

---

## Why a registry exists

When a node calls `eventBus.request(topic, ...)`, the runtime must decide **which node** should handle that topic.

- In non-HTTP discovery modes, the caller can *probe* other nodes (`EXPLORE_CONSUMER`) and pick a target.
- In **HTTP discovery** mode, AppRook uses a central **EventBusRegistryService** on the **active HTTP discovery server**.
  - This allows fast selection (load-balanced) without probing every node.

---

## Main classes and message codes

### EventBus (approok-core)

- `approok-core/src/main/java/com/approok/core/eventbus/EventBus.java`
  - `consumer(topic, handler)` registers a local consumer, then announces to the cluster.
  - `request(...)` routes a single request to one consumer node.
  - `findTargetNode(topic, handler)` resolves the target node.

### Consumer announce (approok-core)

- `approok-core/src/main/java/com/approok/core/eventbus/Consumer.java`
  - `announce(context, targetNodes, handler)` broadcasts that a consumer exists.
  - Sends `TCP_COM_EVENT_BUS_CONSUMER_REGISTRED` to remote nodes.

### Registry abstraction (approok-core)

- `approok-core/src/main/java/com/approok/core/cluster/discovery/EventBusRegistryService.java`
- Default impl: `DefaultEventBusRegistryService` → `AbstractEvetBusRegistryService`
  - Keeps an in-memory `ConcurrentHashMap<String, ConsumerRecord>`.
  - `selectNodes(topic)` returns a random node from `getAvailableNodes(topic)`.

### Discovery implementation provider (approok-web)

- `approok-web/src/main/java/com/approok/web/http/discoveryV2/HttpDiscoveryV2.java`
  - Owns `DefaultEventBusRegistryService evetBusRegistryService`.
  - Exposes it via `getEventBusRegistryService()` so `cluster().getDiscoverySpi()` can serve registry operations.

### TCP message codes used

- `TCP_COM_EVENT_BUS_CONSUMER_REGISTRED`
  - “I have a consumer for topic X” announcement.
  - Payload: topic (as Buffer/string)
  - NodeId: consumer’s nodeId

- `TCP_COM_EVENT_BUS_SELECT_CONSUMER_NODE`
  - Ask discovery server to select a node for a topic.
  - Payload: topic

- `TCP_COM_EVENT_BUS_SELECT_CONSUMER_NODE_RESPONSE`
  - Response from discovery server.
  - Payload: selected nodeId (or null)

---

## The happy-path flow (HTTP discovery)

### 1) Local consumer is created

Caller code:

- `EventBus.consumer(topic, handler)`
  - Adds to `localConsumers`.
  - If clustered, calls `consumer.announce(...)`.

### 2) Consumer is announced to remote nodes

`Consumer.announce(...)`:

- If **this node is the HTTP discovery server** (`context.attributes["isHttpDiscoveryServer"] == true`), it also registers locally into registry:
  - `discoverySpi.getEventBusRegistryService().registerConsumer(topic, nodeId)`

- It sends to each remote node:
  - `TCP_COM_EVENT_BUS_CONSUMER_REGISTRED` (payload = topic)

### 3) Remote nodes receive the announcement

Inbound handling:

- `ComMessageHandler` sees `TCP_COM_EVENT_BUS_CONSUMER_REGISTRED`
- Delegates to:
  - `context.eventBus().getEventBusComMessageHandler().remoteConsumerRegistered(message)`

Inside `EventBus.eventBusComHandler.remoteConsumerRegistered(...)`:

- If **current node is HTTP discovery server**:
  - `registerConsumer(topic, nodeId)` in `EventBusRegistryService`
- Then:
  - `processMessageQueue(topic, true)` → queued requests can start flowing.

### 4) Routing a request

`EventBus.request(...)` calls `findTargetNode(topic, handler)`.

If discovery type is HTTP:

- Builds `TCP_COM_EVENT_BUS_SELECT_CONSUMER_NODE` request
- Finds the discovery node by:
  - scanning `cluster.getAllNodes()` for attribute `isHttpDiscoveryServer==true`
- Sends the request to the discovery node.

Discovery node resolves:

- In `ComMessageHandler` case `TCP_COM_EVENT_BUS_SELECT_CONSUMER_NODE`:
  - `discoverySpi.getEventBusRegistryService().selectNodes(topic)`
  - replies with `TCP_COM_EVENT_BUS_SELECT_CONSUMER_NODE_RESPONSE` holding selected `nodeId`

Caller receives response and then uses `CommunicationSpi.send(targetNode, TCP_COM_EVENT_BUS_REQUEST, ...)`.

---

## Node left cleanup

When a node leaves the cluster, `Cluster.topologyChanged(NODE_LEFT, node)` calls:

- `context.eventBus().getEventBusComMessageHandler().nodeLeft(node)`

Inside `EventBus.eventBusComHandler.nodeLeft(...)`:

- If **current node is HTTP discovery server**:
  - `registry.unregisterConsumer(node.id())`

That prevents discovery from selecting a dead node for future requests.

---

## Recovery after discovery-server restart (2026-02-25 fix)

Problem:
- Under HTTP discovery, the event-bus consumer registry lives in-memory on the discovery server.
- When the discovery process restarts, it loses registry state.
- Nodes reconnect/join successfully, but request routing may fail because `selectNodes(topic)` returns null.

Fix implemented:

1) **On reconnect mesh completion**, each node re-registers its local consumers directly on discovery:
   - Code: `HttpDiscoveryV2.joinAndMesh(reconnect=true)` → `reRegisterLocalConsumersOnDiscovery()`
   - Transport: `TCP_COM_EVENT_BUS_REGISTER_CONSUMER` per topic

2) **Discovery registry has a duplicate guard**:
   - Code: `AbstractEvetBusRegistryService.registerConsumer(topic,nodeId)`
   - Uniqueness key: `(topic,nodeId)`

This ensures the registry is rebuilt after restart and does not grow unbounded on repeated reconnects.

---

## Notes / gotchas

### 1) The discovery-server flag is attribute-based

Most of the HTTP mode logic depends on `ClusterNode.attributes["isHttpDiscoveryServer"]`.

- Request routing tries to *find* the discovery node by scanning for this attribute.
- Registry updates happen only when the current node has this attribute set to `true`.

So, correctness depends on this attribute being set consistently on the **active** discovery server node.

### 2) Duplicate registration guard

Discovery-side registry (`AbstractEvetBusRegistryService`) enforces uniqueness by `(topic,nodeId)`.
This prevents the registry from growing unbounded when nodes re-register consumers after reconnect.

---

## Code pointers (quick grep targets)

- `TCP_COM_EVENT_BUS_CONSUMER_REGISTRED`
- `TCP_COM_EVENT_BUS_SELECT_CONSUMER_NODE`
- `EventBusRegistryService`
- `remoteConsumerRegistered(...)`
- `nodeLeft(...)`