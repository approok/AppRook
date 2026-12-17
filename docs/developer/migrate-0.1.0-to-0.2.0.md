# Upgrade from AppRook 0.1.0 to 0.2.0

Use the steps that apply to your deployment. Keep the 0.1.0 application, its configuration and a restorable backup until the 0.2.0 checks pass. The released 0.1.0 binaries require Java 25. [0.1.0 release notes](release-notes.md)

## Maven and Java

Update every AppRook dependency in the consumer to `0.2.0`, including the parent if you inherit it, the selected providers and `approok-all` if used. Check the Maven dependency tree for mixed AppRook versions. Build and start the application with Java 21 or 25. If you roll back to 0.1.0, restore the matching dependencies and use Java 25.

## BigQuery

Copy the separate Google JDBC driver to each BigQuery node before switching artifacts. Add `-Dapprook.bigquery.jdbc.jar=/absolute/path/to/the-driver.jar` before the main class or `-jar` in the launch command. Keep your existing BigQuery JSON and Application Default Credentials. Verify a BigQuery query and any Gmail integration before directing traffic to the upgraded node. For rollback, restore the 0.1.0 artifacts and launch command. [Driver installation and verification](../../providers/provider-bigquery/README.md#migrate-from-010)

## Cluster TCP

Upgrade all cluster members with their existing settings first. Then follow the peer authentication guide to provision certificates, scope trust to the cluster and enable mutual TLS and peer checks during a coordinated restart. Review TCP discovery separately. For the optional Core inbound frame limits, measure expected traffic and size the communication and discovery limits independently. [Peer authentication](../../SECURITY.md#authenticate-cluster-communication-peers) · [Frame limits and rollback](../core-cluster-tcp-framing.md)

## Stream

The default Stream TCP receiver rejects frames over 4 MiB. Verify the sender's chunk sizes against the receiver limit. For a deployment that sends larger frames, adjust the chunk size or configure the receiver limit before switching traffic. Use the Management Stream view to check completed and interrupted transfers. [Stream examples](../../approok-examples/README.md) · [Management demo](../../approok-examples/management-demo.md)

## Local EventBus replies

Starting with 0.2.0, `eventBusConfig.timeout` limits the wait for a local reply as well as a remote reply. The default is 60 seconds. Measure the response time of long-running local requests before upgrading, set the timeout to match the application's expected response window and verify how the caller handles a timeout. [EventBus configuration](configs/runtime-and-cache.md#set-eventbus-boundaries)

## Embedded MQTT broker

Keep MQTT 3.1.1 settings if your broker does not need the MQTT 5 preview. When you enable the preview with SQLite persistence, the journal upgrades from schema 1 to 2. Before rolling back, wait for expiring sessions to end or close them with Session Expiry set to zero. Reopen with 0.2.0 in MQTT 3.1.1 mode, stop the broker and verify SQLite reports `PRAGMA user_version;` as `1`. Then start the old broker. [Broker journal migration](../../approok-mqtt-broker/README.md)

## Identity and stored ciphertext

JWT issuer and audience requirements are configurable on both the issuer and the validator. Enable an explicit cipher transformation only after backing up stored ciphertext and verifying a migrated copy with the original key pair. Preserve the original data for rollback. [Identity and cipher settings](configs/services.md#identity-and-oauth)

Legacy password records remain readable and keep the existing upgrade on successful sign-in. Check sign-in with a test account that still uses the old record format before switching traffic.

## HTTP endpoints

Keep existing settings for the initial upgrade. When restricting CORS to one origin, set the listener's `origins` string to a single explicit origin and set `allowAdditionalNullOrigin` to `false`. Check a representative browser preflight and the application's credential behavior before switching traffic. An origin wildcard still includes opaque origins. For static serving, opt in to confinement after checking which assets resolve inside each mount. Configure a separate mount for shared assets that live outside it. [Cross-origin access](configs/network.md#cross-origin-access) · [Static file mounts](configs/network.md#confine-a-static-file-mount)

For the CORS policy introduced in AppRook 1.0.0, see [Migrate CORS to AppRook 1.0.0](migrate-cors-to-1.0.0.md).
