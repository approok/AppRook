# Configuration and credential contract

Create a ConfigMap and a TLS Secret for each member in the workload namespace.

| Member | ConfigMap | TLS Secret |
| --- | --- | --- |
| Discovery | approok-reference-discovery-config | approok-reference-discovery-tls |
| Gateway | approok-reference-gateway-config | approok-reference-gateway-tls |
| Auth | approok-reference-auth-config | approok-reference-auth-tls |
| REST A | approok-reference-rest-a-config | approok-reference-rest-a-tls |
| REST B | approok-reference-rest-b-config | approok-reference-rest-b-tls |

Each ConfigMap contains mainClass and application.json. The configuration is mounted at /etc/approok/config/application.json. A separate TLS Secret contains node.p12, trust.p12, node-store-password and trust-store-password. The two stores are mounted under /etc/approok/tls. The passwords are referenced as APPROOK_NODE_STORE_PASSWORD and APPROOK_TRUST_STORE_PASSWORD. The names form the example's input contract; select the actual TLS key and trust material according to the AppRook candidate. Use additional role-specific Secret references for Auth signing keys and HTTPS/application credentials when required. Each REST instance needs independent membership identity even though it offers the same route.

AppRook expands a complete string value in the form $ENV(NAME). JSON numbers and booleans retain their JSON types. Consult [the startup guide](../../../docs/developer/configs/startup.md) for supported configuration and placeholder behavior.

| Configuration field | Reference value or requirement |
| --- | --- |
| type | EventBusApp for Discovery, GatewayApp, AuthApp and RestAPIApp for REST |
| name | Application names matching the final example's service and routing contract |
| appRookConfig.securityProfile | Production |
| eventBusConfig | Required object, with the access policy for the necessary members and services |
| clusterConfig.clusterName, clusterId | Shared cluster name and unique deployment UUID |
| clusterConfig.communicationSpiConfig.localAddress.host | $ENV(POD_IP), supplied by the downward API; verify effective peer bind and advertisement |
| clusterConfig.communicationSpiConfig.localAddress.port | 4381 |
| clusterConfig.discoverySpiConfig.discoveryType | HTTP, when the selected build supports the required secure HTTP Discovery path |
| clusterConfig.discoverySpiConfig.httpDiscoveryServerConfig | Discovery server on Pod IP, port 8381, root path /dsc, with the selected build's HTTPS settings |
| clusterConfig.discoverySpiConfig.discoveryServerAddress | $ENV(APPROOK_DISCOVERY_URL) for the Discovery clients |
| clusterConfig.sslConfiguration and Discovery TLS settings | Mutually authenticated and identity-validated communication according to the selected build |
| endPointConfig | For Gateway, Auth, REST: Pod IP, role port 8443/8444/8445, example route prefix, HTTPS with correct TLS settings |
| gatewayConfig | HTTPS upstream selection and peer certificate validation |
| authOptions | Auth example's provider/signing and authorization settings |
| healthConfig | See below |

The launchers must expose the service and routes, select the Production profile and register any required EventBus consumers. Supply the supported secure HTTP Discovery and Node TCP configuration and validate all advertised addresses. Obtain and verify distinct member identities, including the certificates for newly assigned Pod IP addresses. See [network configuration](../../../docs/developer/configs/network.md). On shutdown the launcher must release listeners and remove membership using the product lifecycle.

The following root-level block is the fixed health listener contract.

```json
{
  "healthConfig": {
    "enabled": true,
    "host": "127.0.0.1",
    "port": 9465,
    "timeoutMs": 250
  }
}
```

Where an application actually registers a local EventBus topic required for serving traffic, add its exact name under healthConfig.requiredEventBusTopics. Health configuration does not enable metrics. Management is configured separately using its authenticated HTTPS endpoint and cluster telemetry settings.

Create all required role configurations, data storage and certificate identities before applying the template. Confirm the launchers, HTTPS peer verification, Auth and routing, and membership requirements against the exact AppRook version. No real credential values are included in this reference.

## Launch the five members

Use these fully qualified class names as the `mainClass` entries in the role ConfigMaps.

| Deployment | Main class |
| --- | --- |
| Discovery | `examples.EventBusByConfigApp` |
| Auth | `com.approok.examples.auth.AuthServiceLauncher` |
| REST A and REST B | `examples.RestApiBasicAuthByConfigApp` |
| Gateway | `examples.GatewayByConfigApp` |

Start Discovery first, then Auth, then the two REST members and finally Gateway. The Auth example reads `APPROOK_AUTH_EXAMPLE_USERNAME`, `APPROOK_AUTH_EXAMPLE_PASSWORD` and `APPROOK_AUTH_EXAMPLE_ROLE` from its environment. Inject these temporary example values from a Secret. Configure HTTPS, JWT signing, an explicit OTP mode and the loopback health listener. Auth installs the example user repository before reporting readiness.

### Wait for authenticated membership

Discovery finishes admission after every existing member confirms the update. A failed or expired attempt removes provisional connections. The server includes its configured `joinTimeoutMillis` in the authenticated coordinator entry. Clients use this window for the final response and keep their local TCP response timeout as a minimum. Older offers without the field retain the 60-second default.

A coordinator can request up to 120 seconds by default. A longer window requires a local TCP response timeout at least as long on each joining member. Clients reject invalid or excessive values before opening member connections. Upgrade clients before relying on a window longer than 60 seconds. Earlier clients can ignore the new field.

### Bind the validation request to the authenticated members

Use the same cluster UUID for Discovery and node transport. Give each member a distinct certificate URI SAN in the form `urn:approok:cluster:<cluster-uuid>:member:<member-uuid>`. The HTTPS certificate also needs the DNS names and IP addresses used to reach that member. For a replacement Pod, keep the member URI and issue a certificate for its current addresses. Wait until the old Pod has left before admitting its replacement.

Set the same `eventBusConfig.sessionValidation` object on all five members. Supply three fields.

| Field | Value |
| --- | --- |
| `topic` | The exact validation topic, for example `example.auth.validate`. Use the same topic in Auth and both REST configurations. |
| `authMemberUri` | The Auth member's certificate URI. |
| `restMemberUris` | An array containing the two distinct REST certificate URIs. |

Keep the general EventBus access list empty for this example. Only the two authenticated REST members can use this route to request session validation from Auth. A reply belongs to the original request and member connection. The policy is fixed for the lifetime of the EventBus. To change the identities or topic, restart with the updated configuration. Existing deployments that omit the block retain their previous routing behavior.

### Configure Gateway upstream trust

In `gatewayConfig.proxyClientConfig.trustStoreConfig`, set `type` to `PKCS12` or `JKS`, `keyStoreFile` to the mounted trust store path, and `password` to a complete environment placeholder such as `$ENV(APPROOK_UPSTREAM_STORE_PASSWORD)`. Mount the trusted certificates and inject that store's password from a Secret. Keep hostname verification on and `trustAll` off. The client uses the same store bytes that it validated at startup. Restart Gateway after replacing the mounted trust store.
