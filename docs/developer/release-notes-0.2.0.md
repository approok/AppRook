# AppRook 0.2.0 release notes

These notes describe the 0.2.0 source candidate. AppRook 0.1.0 is available from Maven Central. [Upgrade from 0.1.0](migrate-0.1.0-to-0.2.0.md) · [AppRook 0.1.0 release notes](release-notes.md)

## Build and run with Java 21

AppRook 0.2.0 targets Java 21 and supports builds with Java 21 and 25. The 0.1.0 binaries still require Java 25. [Build from source](../../README.md#quickstart)

Keep all AppRook modules and providers at the same version. To try the 0.2.0 candidate with a separate Maven application, run `mvn install` in the AppRook source checkout and use `com.approok:approok-core:0.2.0` or the relevant module in the consumer POM. Use the same Maven local repository for both commands. [Maven project guide](user-guide/start-a-maven-project.md)

## Upgrade Google BigQuery

The BigQuery adapter now loads the Google JDBC driver from a separate Maven artifact. Before upgrading, copy the driver JAR and pass its path to the JVM using `-Dapprook.bigquery.jdbc.jar=/path/to/driver.jar`. This applies to both `provider-bigquery` and `approok-all` consumers. The adapter keeps the driver isolated from application dependencies, including Gmail. The provider guide has the exact Maven command, a local initialization check and rollback steps. Live Google Cloud and Storage Read verification are still pending. [Install the JDBC driver and migrate from 0.1.0](../../providers/provider-bigquery/README.md#migrate-from-010)

## Query Snowflake

Add `com.approok.provider:provider-snowflake:0.2.0` explicitly to use Snowflake through the SQL builder. Maven resolves the JDBC driver with the adapter. Live authentication and query verification with a Snowflake account are pending. [Snowflake setup and example](../../providers/provider-snowflake/README.md)

## Cluster TCP settings

Cluster operators can require mutual TLS and restrict accepted serialized message types on the Core communication listener. Enable it in a coordinated restart after upgrading all members and configuring certificates, trust stores and the accepted application types. Review the separate TCP discovery listener policy before deployment. [Authenticate cluster communication peers](../../SECURITY.md#authenticate-cluster-communication-peers)

Core communication and TCP discovery also support separate inbound frame limits. Administrators can set each limit after validating normal traffic. The existing delimiter format and the default limit policy are preserved for 0.1.0 interoperability. [Frame limits and rollout](../core-cluster-tcp-framing.md)

## Stream Management and runnable examples

Management shows the local process's observed Stream links, acknowledgments and recent outcomes. The authenticated snapshot and console share the same data. [Management Stream view](../../approok-examples/management-demo.md)

The examples include persistent cache failover and an MQTT 5 persistent session with a local Mosquitto broker. [Run the examples](../../approok-examples/README.md)

Stream TCP receivers now default to a 4 MiB inbound frame limit. Send larger files with compatible chunks or configure the receiver limit before upgrading. [Stream socket configuration](../../approok-examples/README.md)

The embedded broker has an opt-in MQTT 5 preview for exact-topic QoS 0 and 1 and persistent sessions with Session Expiry. The broker guide covers the journal upgrade, draining pending expiry state and reopening in MQTT 3.1.1 mode before rollback. [Broker setup and journal migration](../../approok-mqtt-broker/README.md)

## Application and runtime changes

- The shared `AppRookApplication` API adds a common type for EventBus applications. The existing `WiApplication` type is available for compatible applications. [Application base and migration](api/application-base.md)
- Local EventBus requests observe the response timeout. Later replies cannot replace a completed timeout result. [EventBus request-reply API](api/eventbus-request-reply.md)
- HTTP Discovery V2 applies a configurable join deadline and expires abandoned entries. [HTTP Discovery V2](../../approok-app/docs/architecture/http-discovery-v2.md)
- A local `QueueCache.next()` call removes the selected entry before it returns. QueueWorker metrics also correct the initial admission rate. [QueueCache API](../../approok-core/src/main/java/com/approok/cache/QueueCache.java) · [Management queue metrics](../../approok-app/docs/README.md#queue-read-api)
- The general JWT provider can require an issuer or an audience. OTP comparisons preserve leading zeros and ignore separator dashes. AuthApp and the cipher CLI support an explicit RSA transformation. Existing ciphertext can still be read in legacy mode. [Identity and cipher settings](configs/services.md#identity-and-oauth)
- Verification of legacy MD5 password digests uses a constant-time digest comparison. Existing record formats and the upgrade after a successful sign-in are preserved. [Password storage and migration](migrate-0.1.0-to-0.2.0.md#identity-and-stored-ciphertext)

## HTTP origins and static paths

HTTP endpoints can disable credentialed CORS responses and the extra allowance for an opaque origin. To restrict CORS to one origin, configure a single named origin on the listener and disable the extra allowance. Static mounts can require resolved files and directory indexes to remain inside the mount. Existing configuration defaults are preserved. [Cross-origin access](configs/network.md#cross-origin-access) · [Confine a static file mount](configs/network.md#confine-a-static-file-mount)
