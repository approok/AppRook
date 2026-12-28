# Prepare to upgrade to AppRook 1.0.0

AppRook 1.0.0 is unreleased. Use this guide to inventory and test a deployment before upgrading. AppRook 0.2.0 is the current published stable release and runs on Java 21 or 25. AppRook 0.1.0, the open-source rename of WiLabs 9.5.36, is available on Maven Central and requires Java 25. [Published 0.2.0 Maven setup](https://github.com/approok/AppRook/releases/tag/v0.2.0) · [0.1.0 release notes](release-notes.md) · [Roadmap](../../ROADMAP.md)

## Maven and Java

1. Check `mvn -version` and use Java 21 or 25 for development and deployment validation of 1.0.0. The artifacts target Java 21. Keep the previous binary, dependency configuration and matching Java runtime for rollback. A return to the published 0.1.0 binaries requires Java 25.
2. When 1.0.0 artifacts are available, use AppRook Maven as the primary release repository or Azure Maven as the alternative. Set all AppRook versions together, including any AppRook parent, selected provider modules and `approok-all` if used. Inspect `mvn dependency:tree` for mixed AppRook versions. Maven Central distribution for 1.0.0 remains pending. [AppRook Maven](https://maven.approok.com/releases/) · [Azure Maven](https://approokmaven.z16.web.core.windows.net/releases/)
3. For release verification, start with an empty Maven local repository for each channel. Configure each run so every AppRook artifact resolves from the channel under test. Verify the release signatures against the trusted signing key, compare corresponding artifact hashes across channels and repeat the Java 21 consumer checks below.

| Consumer | Java 21 check |
| --- | --- |
| Core | Run a standalone EventBus request and assert the greeting reply. [Core consumer](user-guide/start-a-maven-project.md) |
| Web | Bind the greeting service to loopback and check HTTP `200` with a name and `400` without one. [Web consumer](how-to/serve-a-greeting.md) |
| BigQuery | Resolve the provider and adapter at the same AppRook version. Copy the Google JDBC 1.10.0 `all` JAR separately, pass its absolute path with `-Dapprook.bigquery.jdbc.jar`, and verify that the adapter loads it outside the application classpath. [Driver guide](../../providers/provider-bigquery/README.md#install-the-jdbc-driver) |

The Core, Web and BigQuery checks passed on a local Java 21 development snapshot. The BigQuery check covered configuration and isolated driver loading. Repeat these checks with a clean cache against each release repository and validate the final candidate on Java 21 and 25. Verify live queries separately for any BigQuery remote mode listed as supported. Follow the [1.0.0 Maven checks](#maven-and-java) when the signed artifacts are available.

## Java type names

The following 25 mappings were verified against the unsigned 1.0.0 candidate on JDK 21 and 25. The old names remain supported throughout 1.x. Keep old types in public signatures that existing callers depend on. Before changing imports, check custom overrides, configured class names and persisted type names in your application.

| Package | Existing name | AppRook name |
| --- | --- | --- |
| `com.approok.core.app` | `WiApplication` | `AppRookApplication` |
| `com.approok.core.app` | `WiLabsConfig` | `AppRookConfig` |
| `com.approok.core` | `WiRetry` | `AppRookRetry` |
| `com.approok.core.utils` | `WiUUID` | `AppRookUUID` |
| `com.approok.core.threading` | `WiRunnable` | `AppRookRunnable` |
| `com.approok.core.threading` | `WiThread` | `AppRookThread` |
| `com.approok.core.threading` | `WiThreadFactory` | `AppRookThreadFactory` |
| `com.approok.cache` | `WiCache` | `AppRookCache` |
| `com.approok.cache` | `WiCacheConfig` | `AppRookCacheConfig` |
| `com.approok.core.doc` | `WiDocument` | `AppRookDocument` |
| `com.approok.core.telemetry` | `WiTelemetry` | `AppRookTelemetry` |
| `com.approok.core.telemetry` | `WiTelemetryConfig` | `AppRookTelemetryConfig` |
| `com.approok.core.telemetry` | `WiTelemetryType` | `AppRookTelemetryType` |
| `com.approok.core.telemetry` | `WiTelemetryMessage` | `AppRookTelemetryMessage` |
| `com.approok.core.telemetry` | `WiTelemetryBatch` | `AppRookTelemetryBatch` |
| `com.approok.core.telemetry` | `WiTelemetryJson` | `AppRookTelemetryJson` |
| `com.approok.core.telemetry` | `WiTelemetryPool` | `AppRookTelemetryPool` |
| `com.approok.core.telemetry` | `WiTelemetryTopics` | `AppRookTelemetryTopics` |
| `com.approok.core.telemetry` | `WiClusterTelemetryProducer` | `AppRookClusterTelemetryProducer` |
| `com.approok.core.telemetry.payload` | `WiClusterNodeSnapshot` | `AppRookClusterNodeSnapshot` |
| `com.approok.core.telemetry.payload` | `WiClusterSnapshotTelemetry` | `AppRookClusterSnapshotTelemetry` |
| `com.approok.management` | `WiTelemetryCollectorService` | `AppRookTelemetryCollectorService` |
| `com.approok.web.http` | `WiLabsHttpRequestDecoder` | `AppRookHttpRequestDecoder` |
| `com.approok.web.http` | `WiLabsHttpResponseEncoder` | `AppRookHttpResponseEncoder` |
| `examples` | `WiClassLoader` | `AppRookClassLoader` |

- For `AppRookApplication`, pass an `AppRookConfig` to the base constructor and preserve required overrides. [Application base type migration](api/application-base.md)
- `AppRookRetry` uses the `Context.retry` overload accepting `RetryTask`. Retain `WiRetry` where a subclass overrides `onComplate` or reads `mComplateHandler`.
- Keep `WiTelemetryType.class` for operations requiring an enum class. Call `asEnum()` on an `AppRookTelemetryType` value when an existing API expects the enum. Preserve serialized configuration names and topic values. `AppRookTelemetryBatch.setMessages` accepts a `List<WiTelemetryMessage>`.
- Three Web method declarations moved to AppRook superclasses. Ordinary calls worked in the candidate. Code using `getDeclaredMethod` directly on a legacy Web class should look for the declaration in its superclass chain.

## Cluster, Web and Stream

1. Inventory listeners, discovery peers, trust material, timeouts and message sizes. Save the previous configuration and a restorable data backup. Select the production profile for the target deployment and reserve development settings for local work. [Profile selection](configs/startup.md) · [Frame and memory settings](configs/network.md#inbound-frame-limits-and-memory)
2. For TCP Discovery deployments, provision the Node TCP and TCP Discovery trust settings before switching versions. In staging, check that authorized peers join and exchange EventBus messages and that invalid peers are rejected. Test the coordinated switch and rollback. Use the [coordinated telemetry upgrade](#upgrade-and-roll-back-the-telemetry-cache) for any deployment with a shared telemetry cache. In other deployments, verify the exact combination and configuration before using mixed versions. For HTTP Discovery, use its component-specific migration instructions when available and complete production acceptance before switching traffic. [Cluster configuration](configs/network.md#cluster-membership-and-peer-connections) · [Peer authentication](../../SECURITY.md#authenticate-cluster-communication-peers)
3. Check Web HTTPS, body limits and static mounts with representative clients. Compare Stream chunk sizes with receiver limits and exercise an interrupted transfer. Validate cache recovery and data integrity after a node restart. [HTTP settings](configs/network.md) · [Stream and cache examples](../../approok-examples/README.md)

### Upgrade and roll back the telemetry cache

Run all readers and writers of a shared telemetry cache on the same version. Plan one coordinated switch for all of those members. The new sender transmits built-in telemetry records as JSON bytes. The previous reader (`5984b8d`) receives a `byte[]` and cannot reconstruct the typed record. The existing Wi and WiLabs Java API names remain supported throughout 1.x.

1. Pause new telemetry at the producers. Keep consumers active while queued work and in-flight writes drain. Confirm that the queue has drained and check that the collector received and wrote the expected records. If the queue cannot drain safely, postpone the switch and account for the unfinished work. Retain the previous binaries and matching runtime, each member's configuration, and a verified, restorable backup of telemetry data readable by the previous version.
2. Stop all affected members before starting any of them on the new version. Upgrade them together. Use data verified with the target version and keep the previous-format backup separate. Keep the existing message filter and mutual TLS settings in force during both upgrade and rollback.
3. At startup and after a controlled restart, confirm expected membership, exercise representative HTTP and TCP traffic, and check that counters advance as expected for each process. Verify that the collector receives typed telemetry records and that allowed traffic causes no unexpected message filter rejections. Resume normal telemetry after these checks pass. [Telemetry health and queue counters](../../approok-examples/management-demo.md#telemetry-health)

If a check fails, pause telemetry and stop all affected members. Restore the previous version and matching configuration together with a compatible backup for all members. Isolate any data written in the new format from the previous readers. Verify membership, counters, typed telemetry and filter behavior again before resuming the flow. Samples still in flight at shutdown or written after the backup may be lost. This procedure depends on a verified backup and a staging rollback test on the chosen versions.

## Cross-origin access

The development source for 1.0.0 keeps CORS off by default and requires explicit origins when enabled. Follow the dedicated [CORS migration guide](migrate-cors-to-1.0.0.md) for the configuration and rollback details. Inventory the browser applications that need access and record whether they send credentials.

1. Choose the listener that serves the browser. Configure the origin policy on the Gateway for proxied services and on the REST listener for direct access. If an external ingress owns CORS, keep it disabled on the AppRook listener behind that ingress.
2. Replace active wildcard or opaque origins with explicit HTTP(S) origins. Match scheme, host and effective port. The `endPointConfig.corsConfig.origins` setting supports the existing single string and an explicit list. Enable credentials only for clients that require them.
3. Test preflight and ordinary requests from allowed and disallowed origins. Check that proxied responses use the Gateway policy and that the browser receives the expected credential headers. For rollback, restore an earlier verified configuration alongside its matching runtime. Use a verified single-origin configuration or keep CORS disabled if the earlier runtime lacks list support.

## MQTT brokers

The 1.0.0 plan limits the embedded broker to loopback addresses such as `127.0.0.1`. The release candidate must reject wildcard and other non-loopback addresses before binding. Keep the embedded broker for same-host clients. Stage remote clients on an external broker with a trusted TLS certificate before switching traffic.

1. Save the embedded broker configuration and journal. Record client IDs, protocol versions, topic permissions, retained messages and pending QoS 1 deliveries that matter to the application. Plan to drain them or use a transfer procedure supported by the target broker.
2. Point the AppRook MQTT client at the external broker's verified DNS name and TLS port, configure trust and credentials, and preserve the topic mappings and session policy. With MQTT 5, use the same client ID, `cleanStart: false` and a positive `sessionExpirySeconds` for a persistent session. Use one active client per ID.
3. Verify permitted and denied topics, then disconnect a subscriber, publish with QoS 1 and confirm delivery on reconnect. Check that duplicate deliveries are safe for the consumer and that the new broker has the retained messages the application expects. Switch clients after these checks pass. [MQTT client configuration](../../approok-mqtt/README.md) · [JSON configuration](configs/services.md#mqtt-and-rabbitmq)

Restore the previous broker and configuration together when rolling back. If a retained embedded journal has been upgraded, follow its documented schema rollback procedure before reopening it with an older broker. [Embedded broker storage and rollback](../../approok-mqtt-broker/README.md)

## Kubernetes health probes

The 1.0.0 Kubernetes reference keeps the health listener on loopback. Follow the [local image build](../../approok-examples/deployment/kubernetes/README.md#build-a-local-image) and [complete the workload template](../../approok-examples/deployment/kubernetes/README.md#complete-the-workload-template) so liveness and readiness run inside each Pod. Verify the release image and complete the [deployment checks](../../approok-examples/deployment/kubernetes/README.md#deployment-acceptance) before switching traffic.

In staging, check `/livez` and `/readyz` inside the Pod. Verify startup readiness, the response while the service is healthy, and readiness withdrawal at the start of graceful shutdown. Keep the existing service metrics and cluster telemetry in use. Pod IP probes, Helm charts, ready-built images and centralized Prometheus export from Management are planned for 1.2.0. [Existing health signals](configs/operations.md#expose-a-signal-from-one-application)

## Auth endpoints and stored data

Before enabling expiration checks for legacy JWT sessions, upgrade every validator. Follow the [session-token cutover procedure](configs/services.md#retire-session-tokens-without-an-expiration) to enable the requirement and verify that older sessions without an expiration require a new sign-in.

The 1.0.0 plan starts with both Auth encryption and decryption endpoints disabled. If an application needs one, enable that operation explicitly behind HTTPS, require an authenticated identity and grant only its operation-specific permission. Verify failures for plain HTTP, missing identity and missing permission. Repeat for each operation you expose.

Convert legacy ciphertext offline. Back up the original data, identify the source cipher and key, then convert a copy and verify representative records before switching traffic. Stop the conversion if the key is wrong or cannot be identified unambiguously. Keep the untouched backup and old runtime settings for rollback. Check existing sign-in behavior separately with a staging account that represents the stored password format. [Identity and cipher settings](configs/services.md#identity-and-oauth)

## Data providers

The 1.0.0 plan includes 19 database and search targets. Full release acceptance is required for PostgreSQL, MySQL, MariaDB, MongoDB, Redis, Valkey and Elasticsearch in their remote and loopback modes, H2 and DuckDB in local file and memory modes, and SQLite in local file mode. Document the verified scope for the other nine targets: Oracle, YugabyteDB YSQL, SQL Server, ClickHouse, CockroachDB, BigQuery, [Snowflake](../../providers/provider-snowflake/README.md#configuration), Cassandra and [Couchbase](../../providers/docs/log-store-integration-tests.md#couchbase). A target in the inventory does not establish support for every connection mode. Before switching traffic, consult the final support table for the driver, version, operation and mode you use.

For the 1.0.0 candidate's MongoDB driver change, inspect the effective dependency tree and TLS settings after combining your configuration sources. If both `tls` and `ssl` are set, make their values agree before upgrading. If a deployment used the aggregate provider or logging module with 4.3.0, validate the candidate's 4.7.2 client in staging before switching traffic. [MongoDB connection settings](configs/services.md#mongodb-connection-settings)

For database connections, choose TLS and verification settings in the driver or SDK to meet the deployment's requirements. The application developer is responsible for that choice, including trust and endpoint identity verification where required. Verify the selected connection configuration during initial connection and reconnection or pool renewal. Check working local and embedded data paths too. If a needed mode is still awaiting acceptance, retain the previous verified deployment or select a verified mode. [Provider guides and verification](../../providers/docs/data-source-providers.md)

## Example acceptance map

The following examples are in the development source. Use the corresponding lessons as starting points for final release checks, in addition to the standalone Maven consumer verification above.

| Area | Existing example and release check |
| --- | --- |
| Local application and Starter | [Hello World](../../approok-examples/README.md#deploy-a-local-application). Verify the generated Starter project independently when it is available. |
| EventBus | [Request and publish](../../approok-examples/README.md#request-and-publish-on-the-eventbus). Measure a single JVM and two nodes on the final candidate using the [benchmark harness](../../benchmarks/README.md). |
| Cache | [Distributed cache](../../approok-examples/README.md#query-a-distributed-cache), [recovery](../../approok-examples/README.md#recover-a-persistent-cache-after-restart) and [primary failover](../../approok-examples/README.md#hand-off-a-persistent-cache-after-primary-failure). Check correctness and recovery. Cache performance measurement is planned for 1.2.0. |
| Web and Gateway | [HTTP and HTTPS](../../approok-examples/README.md#compare-http-and-https), [Gateway failover](../../approok-examples/README.md#fail-over-to-a-healthy-backend-and-restore-traffic) and the dedicated CORS migration checks. |
| Auth and Stream | [Protected REST endpoint](../../approok-examples/README.md#sign-in-and-call-a-protected-rest-endpoint), [cipher round trip](../../approok-examples/README.md#encrypt-and-decrypt-text) and [TCP file transfer](../../approok-examples/README.md#stream-a-file-between-two-jvms-over-tcp). |
| MQTT | [Embedded broker](../../approok-examples/README.md#publish-a-sensor-reading-through-the-embedded-mqtt-broker) and [MQTT 5 persistent session](../../approok-examples/README.md#receive-an-offline-qos-1-message-with-mqtt-5). Check loopback and external broker migration separately. |
| Health, telemetry and containers | [Health probes](../../approok-examples/README.md#check-invoice-service-liveness-and-readiness), [Prometheus counters](../../approok-examples/README.md#scrape-approok-counters-with-prometheus), [four signals](../../approok-examples/README.md#verify-all-four-signals-for-one-invoice) and the [Management reference cluster](../../approok-examples/management-demo.md). Verify the local image build and inside-Pod probes independently. |
| Providers | [Redis or Valkey](../../approok-examples/README.md#claim-an-expiring-key-in-redis-or-valkey), [Elasticsearch](../../approok-examples/README.md#index-and-search-approok-logs-in-elasticsearch) and the [provider guides](../../providers/docs/data-source-providers.md). Verify each of the 10 release acceptance targets with its own evidence. |
