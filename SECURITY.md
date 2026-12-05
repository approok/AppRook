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
Authenticated connections accept the built-in message envelopes and a restricted
set of serialized field types. For application types carried in the envelope,
such as cache keys or values, use `setAllowedSerializedTypes` with exact binary
class names from trusted code. Use the same class policy on all members. Access
to this port grants participation in cluster messaging. Further restrict access
at the network level.

The 0.1.0 wire format and existing transport settings remain available by default.
Upgrade all members with the option off, then configure and enable it on all
members in a planned restart. Test cache values and other application message
types with the authenticated configuration before enabling it in production.

This setting covers the cluster **communication** socket. Configure transport
security separately for the cluster discovery listener.
