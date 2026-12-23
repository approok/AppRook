# Security Policy

## Report a vulnerability privately

On this repository's GitHub page, open **Security and quality** and select **Report a vulnerability**. If the form is unavailable, open an issue asking for a private reporting contact. Keep the vulnerability details, credentials, and private data out of the public issue.

## Include these details

- The affected AppRook release tag or exact commit and the affected module.
- The environment and the relevant configuration, with private values removed.
- The steps needed to reproduce the issue and the impact you observed.
- Whether you reproduced it on the current default branch, if you checked.

## Coordinate disclosure

Use the private report for follow-up. Coordinate the timing of public disclosure with the maintainers so affected users can receive clear remediation guidance.

## Authenticate cluster communication peers

Enable mutual TLS on the Core cluster communication listener through
`ClusterConfig.getCommunicationSpiConfig()` before starting the cluster. Use a key
store containing this node's private key and certificate, and a dedicated trust
store that trusts only cluster members. Certificates must cover the DNS name or
IP address advertised by each member and support both TLS client and server use.

```java
var communication = clusterConfig.getCommunicationSpiConfig();
communication.setSsl(true);
communication.setKeyStoreConfig(nodeKeyStore);
communication.setTrustStoreConfig(clusterTrustStore);
communication.setClientAuth(io.netty.handler.ssl.ClientAuth.REQUIRE);
communication.setRequirePeerAuthentication(true);
```

The listener authenticates the peer certificate before handing the connection
to the cluster. The client verifies the certificate and the advertised endpoint.

Every cluster connection restricts Java deserialization to built-in protocol
types and explicitly registered application types. This also applies to Java
objects read later from EventBus bodies and cache responses. Before starting
each member, register the same trusted serializable classes by binary name.
Include each application class in a nested value, including serializable base
classes. For an array register its element class.

```java
communication.setAllowedSerializedTypes(java.util.Set.of(
    Order.class.getName(), OrderLine.class.getName()));
```

Include the types used by the services in your cluster. For example, peers
exchanging Management telemetry cache values need
`com.approok.core.telemetry.WiTelemetryMessage` and
`com.approok.core.telemetry.WiTelemetryType`. Peers sharing the standard
worker queue entries need `com.approok.core.worker.QueueEntryImpl`,
`com.approok.core.worker.AbstractQueueEntry`, and
`com.approok.core.type.QueueEntryStatus`, plus any application value types.
Register only the types you use, in the same set as your other trusted classes.

The list is fixed at startup. Package names and wildcard patterns are rejected.
Before upgrading, test both directions with the application types you use.
Production requires mutual TLS. Only Development permits plaintext on loopback,
with the same type restrictions. Restrict access to the cluster ports at the
network level as well.

This setting covers the cluster **communication** socket. Configure transport
security separately for the cluster discovery listener.
