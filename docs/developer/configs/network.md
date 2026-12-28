# Cluster, HTTP and Gateway

A clustered REST service can open separate sockets for peer messages and HTTP requests. Configure the address for the caller you expect. In the Gateway lesson, peers find the orders service through discovery, then the Gateway forwards an HTTP request to that service's HTTP listener. [Gateway example](../../../approok-examples/src/main/java/com/approok/examples/gateway/GatewayExampleLauncher.java)

## Cluster membership and peer connections

Omit `clusterConfig` for a standalone application. When you include it, the initializer asks the builder for a clustered application. Give participating nodes a shared `clusterName`, a discovery configuration and a communication address reachable by their peers.

| Path under `clusterConfig` | Choices and behavior |
| --- | --- |
| `clusterId` | Stable deployment ID shared by the cluster members. Use a canonical lowercase UUID and keep it when changing `clusterName`. |
| `discoverySpiConfig.discoveryType` | `TCP` (default) or `HTTP`. TCP discovery has `ips` and `subnets` for locating candidates. HTTP discovery uses a discovery server. |
| `discoverySpiConfig.httpDiscoveryServerConfig` | Configures the discovery HTTP listener on the server node. Its `host`, `port` and `rootPath` identify the discovery service. |
| `discoverySpiConfig.httpDiscoveryServerConfig.joinTimeoutMillis` | Positive time limit for an active join to finish its TCP mesh. Defaults to `60000` ms. An expired attempt is removed and the next waiting node can join. |
| `discoverySpiConfig.discoveryServerAddress` | URL used by an HTTP discovery client. `httpDiscoveryClientConfig` holds its connection options. Use the server's discovery URL, including its root path. |
| `discoverySpiConfig.documentation` | Controls the Discovery documentation catalog, including whether it is enabled, listener, path, access and links to the Gateway's documentation. |
| `communicationSpiConfig.localAddress` | Peer transport bind address for this node. Each node on the same host needs a distinct listening socket. |
| `communicationSpiConfig.connectTimeout` / `messageResponseTimeout` | TCP connect and cluster-message response deadlines, respectively. Defaults are `2000` and `1000` ms. `reconnectAttempts` and `reconnectInterval` configure reconnect behavior. |
| `sslConfiguration` / `connectionLostDelay` | Cluster transport TLS settings and the delay for declaring a lost connection. The default delay is `4000` ms. |

For JKS and PKCS12, set `clusterConfig.sslConfiguration.keyStorePassword` to the password for the member's key store and `trustStorePassword` to the password for its trust store. Before upgrading, check both settings on every member. The runtime uses each value only for its own store. If both stores use the same password, supply it in both fields.

For example, set `"clusterId": "a7aa2f85-c908-4f2d-8a31-c4519b7bc501"` inside `clusterConfig` in JSON, or use `ClusterConfig.setClusterId(String)` in Java. Assign a UUID to each deployment and keep a copy with its deployment settings.

With mutual TLS over Node TCP and TCP discovery, give each member a distinct URI SAN of the form `urn:approok:cluster:<cluster-id>:member:<member-id>`. Use a lowercase UUID for the member ID and keep it when renewing that member's keys and certificates. All four client and server TLS settings for the same node must select that member identity before the listeners bind. Server certificates also need DNS or IP SANs matching the addresses used by peers. A Node TCP connection is accepted only for the member authenticated on its corresponding TCP discovery session.

TCP discovery deployments in Production and Legacy require mutual TLS on both transports. Development can use plaintext only when both ends of each connection use loopback. Use a concrete local IP address for each listener. Before upgrading, save the previous working configuration and trust material, provision the new certificates for every member, and verify both advertised endpoints. Plan a coordinated restart unless you have verified a secure mixed-version deployment. For rollback, restore the previously verified secure configuration across all members together.

The distributed cache lesson starts an HTTP discovery server, a store and a client in one JVM. All three have individual peer TCP addresses. [Discovery options](../../../approok-core/src/main/java/com/approok/core/cluster/discovery/DiscoveryConfig.java) · [Communication options](../../../approok-core/src/main/java/com/approok/core/socket/spi/CommunicationSpiConfig.java) · [Cluster settings](../../../approok-core/src/main/java/com/approok/core/cluster/ClusterConfig.java) · [Discovery publication options](../../../approok-core/src/main/java/com/approok/core/documentation/DiscoveryDocumentationConfig.java) · [Distributed cache lesson](../../../approok-examples/src/main/java/com/approok/examples/cache/DistributedCacheExample.java)

### Inbound frame limits and memory

Set `clusterConfig.communicationSpiConfig.maxInboundFrameBytes` and `clusterConfig.discoverySpiConfig.maxInboundFrameBytes` before starting the listeners. Use positive byte limits excluding the delimiter, or zero for the channel default. Register the application message classes and their serializable nested types with `setAllowedSerializedTypes` on every member.

Node TCP and TCP Discovery share one runtime budget under `appRookConfig.tcpMemory`. Set `totalBytes` and reserve part of it with `reservedBytes` for Discovery and membership. Size ordinary traffic for the remaining budget. `SIMPLE` uses hard limits. Distinguish the per-connection and pressure settings in `ADAPTIVE` from the shared budget.

[Transport profiles and worked JSON examples](../../../approok-examples/cluster-transport.md#frame-and-memory-limits) · [Transport and channel budget API](../api/README.md#cluster-transport-api)

## Bind an HTTP endpoint

The following extract binds a loopback HTTP service. Port `0` asks the OS to choose an available port. In a complete startup file, add the role, name and EventBus object from [Startup files](startup.md#select-the-role).

```json
{
  "endPointConfig": {
    "host": "127.0.0.1", "port": 0, "rootPath": "/api",
    "workerThreads": 1, "ssl": false
  }
}
```

| Field in `endPointConfig` | What to choose |
| --- | --- |
| `host`, `port`, `rootPath` | Set the listener address and route prefix. Use `/` for the root. The initializer checks for a leading slash. |
| `ssl`, `sslConfiguration` | For HTTPS set `ssl: true` and supply the server key material. The CRM profile uses `keyStoreType: "PKCS12"`, `keyStoreFilePath` and `keyStorePassword`. The HTTPS lesson builds its loopback key material in Java. |
| `maxBodySize`, `maxHeaderSize`, `maxInitialLineLength`, `maxChunkSize` | Defaults are `5242880`, `8192`, `4096` and `8192` bytes. They bound different parts of an inbound HTTP request. |
| `compressionSupported`, `compressionLevel` | Compression support defaults to `false`. The configured level defaults to `6`. |
| `httpSecurityConfig`, `corsConfig` | Configure the request authentication policy and cross-origin access. For a scoped OAuth route, place `oauthResourceServer` inside `httpSecurityConfig`. |
| `webSocketEnabled`, `webSocketConfig` | WebSocket support defaults to `false`. Use the WebSocket options when configuring an upgrade and the bridge. |
| `routeDrainTimeout` | Time budget for draining a route, default `30000` ms. |

The REST server applies `maxBodySize` to the entire request body, including multipart boundaries and form fields. A body exactly at the limit is accepted. If the declared length or the accumulated bytes exceed the limit, the server returns HTTP 413 and closes the connection before dispatching the request to a route. The default upload handler saves files only after the complete body passes this check.

[HTTP server options](../../../approok-web/src/main/java/com/approok/web/config/HttpServerConfig.java) · [TLS options](../../../approok-core/src/main/java/com/approok/core/SslConfig.java) · [Complete HTTPS startup profile](../../../approok-examples/src/main/resources/examples/oauth/crm-api.json) · [WebSocket bridge lesson](../../../approok-examples/README.md#bridge-websocket-requests-to-the-eventbus)

### Cross-origin access

Set `endPointConfig.corsConfig` on the listener the browser reaches. When the browser connects through AppRook Gateway, enable CORS on the Gateway and leave the backend policy off. The Gateway applies its own policy to the response and filters upstream CORS headers and trailers. A REST listener that serves browsers directly uses its own settings. An external ingress that manages CORS can do so with the AppRook listener policy disabled.

| CORS setting | Effective default and use |
| --- | --- |
| `allow` | `false`. Set it to `true` together with at least one concrete origin. An enabled policy with no origins or an empty list sends no CORS permission. |
| `origins` | One HTTP(S) origin string or an array of origin strings. Use the browser application's scheme, host and port. Omit the standard port or use its explicit form. Leave out any path, query, fragment and user information. An enabled wildcard or malformed origin stops startup. |
| `allowCredentials` | `false`. Choose `true` explicitly if the named browser application needs credentials. |
| `allowAdditionalNullOrigin` | The legacy setting can be omitted or set to `false`. An enabled policy rejects `true`, and opaque origins receive no permission. |
| `allowedMethods`, `allowedHeaders` | List the methods and header names the browser uses. An omitted header list keeps the legacy wildcard header value. List header names explicitly for a credentialed client. |

For a browser application at `https://console.example.com` that requests a public GET endpoint, use this policy.

~~~json
{
  "allow": true,
  "origins": ["https://console.example.com"],
  "allowCredentials": false,
  "allowedMethods": ["GET"]
}
~~~

In Java, use `allowOrigins(String)` for one origin or `allowOriginList(List<String>)` for a list. The old `allowCrosOrigin()` shortcut enables a policy with an explicit origin already configured. See [Migrating CORS to 1.0.0](../migrate-cors-to-1.0.0.md) for conversion, checks and rollback.

### Confine a static file mount

Set `endPointConfig.httpPaths` on a REST listener to map URL prefixes to local paths. For example, a listener at `/api` with `"/assets": "/srv/approok/public"` serves files beneath `/api/assets`. Java applications can register a mount with `HttpRouter.routeFile`.

Set `endPointConfig.confineStaticFilesToRoot: true` to check the real paths of served files and directory indexes against the mount's real path. A mount may name a directory symlink explicitly. Links within its resolved tree can point to files inside that tree. The listener checks the resolved file's extension and visibility. Use a separate explicit mount for shared assets outside the original tree. Keep the directories and their ancestors writable only by trusted deployment operators so the checks and file open see a stable layout.

Existing listeners use their previous file lookup by default. Before enabling confinement, verify links, file extensions and directory index URLs used by your deployment. To restore previous lookup behavior, remove the field or set it to `false`.

## Gateway

The Gateway accepts incoming requests on `endPointConfig` and forwards them according to `gatewayConfig`. If a request times out, first find out how far it got. The settings below belong under `gatewayConfig.proxyClientConfig`.

| What do you observe? | Which timeout applies? |
| --- | --- |
| The Gateway is still trying to obtain a connection to the upstream. | Check `acquireTimeout` and whether all connections for that endpoint are in use. The acquisition budget includes waiting in the pool and establishing a new connection. |
| The whole exchange runs out of time, even though some data is arriving. | Check `requestTimeout`. It starts before the Gateway acquires a connection and keeps running while the response streams. |
| The upstream started its response, then the Gateway waited too long for the next chunk. | Check `responseBodyTimeout`. It applies while waiting for another upstream read. If the upstream has yet to start its response, check `responseTimeout` instead. |

[Connection acquisition](../../../approok-web/src/main/java/com/approok/web/http/client/HttpProxyClientPool.java) · [Exchange and upstream read deadlines](../../../approok-web/src/main/java/com/approok/web/http/HttpProxySourceHandlerAdapter.java)

| Path under `gatewayConfig` | Default | Effect |
| --- | --- | --- |
| `openApiEnabled`, `swaggerUiEnabled` | Both `false` | Enable OpenAPI to serve `/openapi.json`. Enable both flags to serve the Swagger UI as well. |
| `loadBalancingPolicy` | `RANDOM` | `LEAST_LOADED_OF_TWO` samples two distinct eligible upstream addresses and picks the one with fewer active assignments on this Gateway. Ties are random. An explicit selection by a custom Gateway SPI wins. |
| `rerouteOnEndpointQueueFull` | `false` | Allow an unsent request to try another eligible endpoint when only the selected endpoint's wait queue is full. Alternate acquisitions require immediate capacity. The existing limit of three reselections and the request deadline apply. |
| `maxRequestBodyBytes` | `8388608` bytes | Maximum body buffered by the proxy before forwarding. |
| `proxyClientConfig.maxConnectionsPerEndpoint` / `maxTotalConnections` | `256` / `1024` | Counts connecting, leased and idle sockets per upstream endpoint and across the pool. |
| `proxyClientConfig.maxPendingAcquiresPerEndpoint` / `maxPendingAcquires` | `1024` / `4096` | Maximum queued acquisitions per endpoint and across the pool. |
| `proxyClientConfig.acquireTimeout` / `requestTimeout` / `responseBodyTimeout` | `5000` / `120000` / `30000` ms | Limits the wait for a pooled connection, the total exchange, and the gap between upstream response chunks, respectively. A zero request or response-body timeout disables that deadline. |
| `proxyClientConfig.idleSocketTimeout` | `10000` ms | Idle connection lifetime in the pool. |
| `proxyClientConfig.endpointFailureThreshold` / `endpointRecoveryDelay` | `3` / `5000` ms | Consecutive transport failures before temporary exclusion and delay before a recovery attempt. |
| `trafficCountryFile`, `proxyDebug` | Optional | Select the local country lookup data or configure sampled proxy diagnostics. |

For replicas with different response times, both policies can be enabled independently. Set either option back to its default to restore its previous behavior.

```json
{
  "gatewayConfig": {
    "loadBalancingPolicy": "LEAST_LOADED_OF_TWO",
    "rerouteOnEndpointQueueFull": true
  }
}
```

Each Gateway exposes `activeRequests` per upstream in `endpointSnapshots()` and the periodic proxy pool log. An assignment starts when routing selects an upstream and finishes on completion, cancellation, failure or reselection. It includes time waiting for the upload and forwarding the response. Divide the change in `assignmentNanos` by the change in `finishedAssignments` for mean assignment duration in nanoseconds. For mean time spent in the connection wait queue, use `queueWaitNanos` and `queueWaits` in the same way. Both queue counters include cancelled and expired waits. Each duration and count is sampled together. For a catalog-only endpoint, counters restart after the last owner, assignment and connection disappear. Start a new measurement interval when it rejoins. Addresses also used by an independent proxy route retain their normal pool lifetime. A zero count means there were no samples in that interval.

[Gateway config](../../../approok-web/src/main/java/com/approok/web/config/GatewayConfig.java) · [Proxy client config](../../../approok-web/src/main/java/com/approok/web/config/HttpClientConfig.java) · [HTTP contract and paths](../api/gateway-openapi.md)

## Run the example

With the [examples classpath](README.md#run-your-first-configuration), run `java -cp "$exampleCp" com.approok.examples.gateway.GatewayExampleLauncher`. The launcher creates the discovery, service and Gateway configurations in Java. The bundled JSON supplies the order ID. Look for `Gateway request and REST response verified`. [GatewayExampleLauncher.java](../../../approok-examples/src/main/java/com/approok/examples/gateway/GatewayExampleLauncher.java) · [Order settings](../../../approok-examples/src/main/resources/examples/gateway/gateway.json) · [Gateway lesson](../../../approok-examples/README.md#route-a-rest-request-through-the-gateway)
