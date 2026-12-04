# Gateway OpenAPI endpoints

Use the Gateway HTTP listener to discover published REST operations in a running cluster. The Gateway builds the document from its current route table. This page describes the HTTP contract in `com.approok:approok-web:0.1.0`. [Gateway configuration](../../../approok-web/src/main/java/com/approok/web/config/GatewayConfig.java) · [HTTP handler](../../../approok-web/src/main/java/com/approok/web/http/GatewayDocumentation.java)

## Configuration

| JSON field | Default | Effect |
| --- | --- | --- |
| `gatewayConfig.openApiEnabled` | `false` | Serves the generated OpenAPI document on the Gateway listener. |
| `gatewayConfig.swaggerUiEnabled` | `false` | Serves the read-only Swagger UI when OpenAPI is also enabled. |

A REST service attaches a `ChannelDocument` to a route with `.document(document, true)` to publish its operation. The example describes the optional string query parameter `orderId` and the successful response before registering the request handler. [Orders route in GatewayExampleLauncher](../../../approok-examples/src/main/java/com/approok/examples/gateway/GatewayExampleLauncher.java)

## Requests and responses

| Method and listener path | Response when enabled |
| --- | --- |
| `GET /openapi.json` | HTTP 200, `application/json`. The `paths` object groups the published operations by their Gateway-facing path. |
| `GET /swagger-ui/` | HTTP 200, HTML. The page loads the document from the same listener. |
| `GET /swagger-ui` | HTTP 307 with the relative location `swagger-ui/`. |

The documentation endpoints use paths at the listener root. The service operations inside the document include the configured Gateway and service prefixes. For the Orders example, inspect `paths["/api/orders/status"].get` in the response to `GET /openapi.json`. The example uses loopback HTTP and sends the request without credentials. When an upstream owns a matching route, normal forwarding takes precedence.

## Route withdrawal

After Orders withdraws its route, Gateway updates its catalog. During propagation a request to the service route can receive HTTP 503. The example checks for both the final HTTP 404 on the service route and the absence of its path in the refreshed OpenAPI document.

## Run the example

The launcher starts discovery, Orders and Gateway in one JVM, checks the response and the published operation, then withdraws the route and shuts down. Look for `Gateway OpenAPI and Swagger UI verified` and `Gateway withdrawal verified: 404 and route removed from OpenAPI`. [GatewayExampleLauncher.java](../../../approok-examples/src/main/java/com/approok/examples/gateway/GatewayExampleLauncher.java) · [Configuration](../../../approok-examples/src/main/resources/examples/gateway/gateway.json) · [Run instructions](../../../approok-examples/README.md#route-a-rest-request-through-the-gateway)
