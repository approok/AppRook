# Cluster, HTTP and Gateway

A clustered REST service can open separate sockets for peer messages and HTTP requests. Configure the address for the caller you expect. In the Gateway lesson, peers find the orders service through discovery, then the Gateway forwards an HTTP request to that service's HTTP listener. [Gateway example](../../../approok-examples/src/main/java/com/approok/examples/gateway/GatewayExampleLauncher.java)

## Cluster membership and peer connections

Omit `clusterConfig` for a standalone application. When you include it, the initializer asks the builder for a clustered application. Give participating nodes a shared `clusterName`, a discovery configuration and a communication address reachable by their peers.

| Path under `clusterConfig` | Choices and behavior |
| --- | --- |
| `discoverySpiConfig.discoveryType` | `TCP` (default) or `HTTP`. TCP discovery has `ips` and `subnets` for locating candidates. HTTP discovery uses a discovery server. |
| `discoverySpiConfig.httpDiscoveryServerConfig` | Configures the discovery HTTP listener on the server node. Its `host`, `port` and `rootPath` identify the discovery service. |
| `discoverySpiConfig.httpDiscoveryServerConfig.joinTimeoutMillis` | Positive time limit for an active join to finish its TCP mesh. Defaults to `60000` ms. An expired attempt is removed and the next waiting node can join. |
| `discoverySpiConfig.discoveryServerAddress` | URL used by an HTTP discovery client. `httpDiscoveryClientConfig` holds its connection options. Use the server's discovery URL, including its root path. |
| `discoverySpiConfig.documentation` | Controls the Discovery documentation catalog, including whether it is enabled, listener, path, access and links to the Gateway's documentation. |
| `communicationSpiConfig.localAddress` | Peer transport bind address for this node. Each node on the same host needs a distinct listening socket. |
| `communicationSpiConfig.connectTimeout` / `messageResponseTimeout` | TCP connect and cluster-message response deadlines, respectively. Defaults are `2000` and `1000` ms. `reconnectAttempts` and `reconnectInterval` configure reconnect behavior. |
| `sslConfiguration` / `connectionLostDelay` | Cluster transport TLS settings and the delay for declaring a lost connection. The default delay is `4000` ms. |

The distributed cache lesson starts an HTTP discovery server, a store and a client in one JVM. All three have individual peer TCP addresses. [Discovery options](../../../approok-core/src/main/java/com/approok/core/cluster/discovery/DiscoveryConfig.java) · [Communication options](../../../approok-core/src/main/java/com/approok/core/socket/spi/CommunicationSpiConfig.java) · [Cluster settings](../../../approok-core/src/main/java/com/approok/core/cluster/ClusterConfig.java) · [Discovery publication options](../../../approok-core/src/main/java/com/approok/core/documentation/DiscoveryDocumentationConfig.java) · [Distributed cache lesson](../../../approok-examples/src/main/java/com/approok/examples/cache/DistributedCacheExample.java)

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

[HTTP server options](../../../approok-web/src/main/java/com/approok/web/config/HttpServerConfig.java) · [TLS options](../../../approok-core/src/main/java/com/approok/core/SslConfig.java) · [Complete HTTPS startup profile](../../../approok-examples/src/main/resources/examples/oauth/crm-api.json) · [WebSocket bridge lesson](../../../approok-examples/README.md#bridge-websocket-requests-to-the-eventbus)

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
| `maxRequestBodyBytes` | `8388608` bytes | Maximum body buffered by the proxy before forwarding. |
| `proxyClientConfig.maxConnectionsPerEndpoint` / `maxTotalConnections` | `256` / `1024` | Counts connecting, leased and idle sockets per upstream endpoint and across the pool. |
| `proxyClientConfig.maxPendingAcquiresPerEndpoint` / `maxPendingAcquires` | `1024` / `4096` | Maximum queued acquisitions per endpoint and across the pool. |
| `proxyClientConfig.acquireTimeout` / `requestTimeout` / `responseBodyTimeout` | `5000` / `120000` / `30000` ms | Limits the wait for a pooled connection, the total exchange, and the gap between upstream response chunks, respectively. A zero request or response-body timeout disables that deadline. |
| `proxyClientConfig.idleSocketTimeout` | `10000` ms | Idle connection lifetime in the pool. |
| `proxyClientConfig.endpointFailureThreshold` / `endpointRecoveryDelay` | `3` / `5000` ms | Consecutive transport failures before temporary exclusion and delay before a recovery attempt. |
| `trafficCountryFile`, `proxyDebug` | Optional | Select the local country lookup data or configure sampled proxy diagnostics. |

[Gateway config](../../../approok-web/src/main/java/com/approok/web/config/GatewayConfig.java) · [Proxy client config](../../../approok-web/src/main/java/com/approok/web/config/HttpClientConfig.java) · [HTTP contract and paths](../api/gateway-openapi.md)

## Run the example

With the [examples classpath](README.md#run-your-first-configuration), run `java -cp "$exampleCp" com.approok.examples.gateway.GatewayExampleLauncher`. The launcher creates the discovery, service and Gateway configurations in Java. The bundled JSON supplies the order ID. Look for `Gateway request and REST response verified`. [GatewayExampleLauncher.java](../../../approok-examples/src/main/java/com/approok/examples/gateway/GatewayExampleLauncher.java) · [Order settings](../../../approok-examples/src/main/resources/examples/gateway/gateway.json) · [Gateway lesson](../../../approok-examples/README.md#route-a-rest-request-through-the-gateway)
