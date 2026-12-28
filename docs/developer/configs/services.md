# Services, clients and providers

To configure a service hosted by the initializer, find its `type` and section in the [startup table](startup.md#select-the-role). To connect a caller to a broker or a data store, look at the code that creates that client. These two sides often take different options.

## Identity and OAuth

When calling `generateToken` directly, supply an explicit expiration. With the default `manageTokens=false`, the Auth logout endpoint returns HTTP 501. Clients can discard their local token, but a signed token remains valid until expiry. Enable `manageTokens` for server-side revocation. Logout then returns HTTP 204 after recording revocation in the managed token cache.

Use PBKDF2 for password sign-in. To migrate legacy MD5 accounts, set a deadline with `UserRepository.setLegacyPasswordUpgradeUntil(Instant)` and support a conditional password update. Sign-in requires the upgrade to succeed before the deadline. Legacy upgrades are disabled by default. Reset passwords for accounts with unsupported verifiers or accounts that cannot be upgraded. Base64 remains available for OTP material.

| Role and section | Decisions made here | Example or contract |
| --- | --- | --- |
| `AuthApp` → `authOptions` | Select signing material and a compatible algorithm. `tokenLifeTime` defaults to `1` and `tokenLifeTimeUnit` to `DAYS`. `manageTokens` and `forceSingleToken` default to `false`. `otpConfig` and `captchaConfig` configure additional login checks. The Java factories accept either a signing keystore or an HMAC secret. | [AuthOptions](../../../approok-security/src/main/java/com/approok/security/AuthOptions.java) · [Sign-in lesson](../../../approok-examples/README.md#sign-in-and-call-a-protected-rest-endpoint) |
| `AuthApp` → `cipherOptions` | Optional application cipher settings. The standalone encryption lesson supplies its own input text and constructs its cipher in Java. | [CipherOptions](../../../approok-security/src/main/java/com/approok/security/CipherOptions.java) · [Cipher lesson](../../../approok-examples/README.md#encrypt-and-decrypt-text) |
| `OAuthAuthorizationServerApp` → `oauthAuthorizationServer` | Set `issuer`, `audience`, signing key reference, alias and password. Define allowed `scopes`. Under `clients`, each client has its own grant types and scopes. The machine-client profile uses `client_credentials` and a secret. The PKCE profile uses `authorization_code`, registered `redirectUris` and `userLogin`. | [Machine-client issuer](../../../approok-examples/src/main/resources/examples/oauth/crm-auth.json) · [PKCE issuer](../../../approok-examples/src/main/resources/examples/oauth/crm-auth-code.json) |
| `RestAPIApp` → `endPointConfig.httpSecurityConfig.oauthResourceServer` | Match issuer and audience to the issuer profile. The CRM API uses `defaultPolicy: "deny"` and grants named scopes by HTTP method and path. A client that holds `customers.read` can call the read route. The write route requires `customers.write`. | [Protected API profile](../../../approok-examples/src/main/resources/examples/oauth/crm-api.json) · [CRM client credentials lesson](../../../approok-examples/README.md#protect-the-crm-api-with-oauth-client-credentials) |
| `RestAPIApp` → `application.oauthConnections` or `application.oidcLogin` | Select the OAuth connections application for delegated API access or browser login. Connect a Google Calendar account with the former and sign a user in with the latter. | [Calendar profile](../../../approok-examples/src/main/resources/examples/oauth/crm-google-calendar.json) · [OIDC profile](../../../approok-examples/src/main/resources/examples/oauth/crm-google-oidc.json) · [Combined CRM lesson](../../../approok-examples/README.md#run-the-combined-oauth-and-google-crm) |

For the general JWT provider, set `authOptions.expectedIssuer` to require an exact `iss` match and `authOptions.expectedAudience` to require the configured value in `aud`. The options are independent and apply to token verification and managed claim updates. AuthApp includes configured values when signing new tokens. If the options are omitted, existing token handling continues. When enabling the checks, apply the same settings to issuing and validating instances. Clients whose tokens lack the expected claims must sign in again. To retain the existing AuthApp issuer, set `expectedIssuer` to `wilabsAuth`.

### Retire session tokens without an expiration

New AppRook session tokens always require a signed expiration. The `authOptions.rejectTokensWithoutExpiry` JSON boolean controls verification of older tokens. It defaults to `false`. No date or software upgrade enables it automatically.

1. Upgrade every AuthApp and every embedded or standalone JWT validator. Keep the setting absent during the rollout. Preserve existing revocation records. For managed logout, all validators must continue to use the same managed token cache.
2. Once every validator supports the option, set `rejectTokensWithoutExpiry` to `true` in each validator's `authOptions`, or call `AuthOptions.setRejectTokensWithoutExpiry(true)` in Java. Keep this setting in restart configurations. An active validator rejects a reload that would disable the requirement.
3. Drain old instances and outstanding requests. Confirm each validator rejects an undated token and still accepts an eligible timed token before declaring the cutover complete. Users with undated sessions must sign in again. Updating a claim or completing an OTP challenge cannot extend an undated session after cutover.

The setting applies with either value of `manageTokens`. It does not enable server-side logout for stateless sessions. AuthApp periodically removes expired revocations for timed tokens. It retains undated revocations even after local cutover because another validator may still need them. A restart with an old configuration can restore legacy acceptance.

### Select an explicit cipher transformation

AuthApp and the cipher CLI support `cipherOptions.useConfiguredTransformation`. When this setting is absent or `false`, they use the same JCA lookup by `algorithm` as 0.1.0. An existing `transformation` value alone does not change how data is read or written. With `true`, use `algorithm: "RSA"`, a 2048-bit RSA key, and an explicit provider-supported transformation. Supported forms are `RSA/ECB/PKCS1Padding` and `RSA/ECB/OAEPWithSHA-<bits>AndMGF1Padding` with `bits` set to `1`, `224`, `256`, or `384`.

With explicit transformation enabled, AuthApp validates the replacement JWT provider and Cipher before activating either. A live auth update can include the current HTTP settings. To change the HTTP listener, update the startup configuration and restart the service.

For a dataset written by 0.1.0, back it up and pause writes while migrating. Keep the original key pair, read the old data in legacy mode, and write a separate copy with the selected transformation. Verify that the new reader recovers the original data before switching every reader and writer to the new setting and dataset. Keep the original copy for rollback. Each mode reads data with its own configured transformation, so the application must keep track of which dataset uses which setting.

## Logging

Use `logger` on a producing node to select its outputs. Use `loggerConfig` on a `LoggingApp` to configure the service that receives and stores or forwards records.

| Location | Options and effect |
| --- | --- |
| `logger.providers[]` | Each entry has a case-sensitive `type`. `CONSOLE` adds the default console output. `FILE` writes a local file. `EVENT-BUS` and `WEB` send records through application-dependent outputs. Omitting the list adds console output. An empty list adds no regular output through this list. |
| `logger.providers[]` with `type: "FILE"` | Choose `localLogFilePath`, `localLogFileNamePattern`, `localFileSizeLimit` in bytes, `maximumLocalFileCount` and `logLevels`. `format` defaults to `XML`. Choose `JSON_LINES` for a structured record per line. |
| `logger.audit` | Supply a separate `providers` array for audit records. An audit object defaults `enabled` to `true`. Set it to `false` to skip its providers. |
| `loggerConfig` | `announceAddress` selects the service address, `cachedLogCount` controls the record cache and `pushBatchSize` sets the push batch. A configured `userRepository.users` array installs a basic-auth user repository on the service. |
| `loggerConfig.otlp` | Use the collector's full log ingestion `endpoint`, `serviceName` and any `approvedMessages` mappings from exact text to event names. The lesson configures `/v1/logs`. |
| Java SLF4J output | Add `approok-slf4j` and configure its output adapter and logging backend as shown in the lesson. The JSON provider switch above recognizes four types. |

[Output selection](../../../approok-app/src/main/java/com/approok/app/ApplicationInitializer.java) · [File output](../../../approok-core/src/main/java/com/approok/core/log/FileLogOutputConfig.java) · [Logger service configuration](../../../approok-log/src/main/java/com/approok/log/config/LoggerConfig.java) · [OTLP example JSON](../../../approok-examples/src/main/resources/examples/log/logging-otlp.json) · [SLF4J lesson](../../../approok-examples/README.md#send-approok-and-netty-logs-to-one-slf4j-backend)

Console writes from Netty loops use a bounded background queue. A full queue rejects the write through the provider future. During application shutdown, a `WEB` output stops admitting new records and submits any partial batch. The drain has a five-second delivery budget. If delivery fails or exceeds that budget, the application still stops and reports the failure through the shutdown callback.

## MQTT and RabbitMQ

| Consumer | Configuration choices |
| --- | --- |
| Embedded broker, `mqttBrokerConfig` | `protocols` supports `["3.1.1"]`. Each entry in `listeners` sets `host`, `port`, optional `tls` and `allowRemoteAnonymous`. Defaults are loopback, plain TCP, port `1883` and remote anonymous access disabled. With TLS and an unspecified port, the port is `8883`. With port `0` the OS selects it. |
| Broker storage and limits | `store.type` defaults to `memory`. `journal` requires a directory exclusively owned by the broker and the SQLite JDBC driver. `store.stopTimeoutMillis` defaults to `5000` for the journal. `limits` bounds client connections (default `1000`), packet bytes (`262144`), subscriptions per session (`64`), fan-out jobs and bytes, and in-flight and persistent session state. |
| MQTT client, `MqttConfig` | Choose `protocolVersion` explicitly when connecting to the embedded broker. The client parser defaults to `"5"` and the embedded broker accepts `"3.1.1"`. Use `session.cleanSession` for 3.1.1 or `session.cleanStart` and `session.sessionExpirySeconds` for 5. Mixing the two sets of session fields fails validation. Named `publishers` set topics, QoS and retain behavior. Named `subscriptions` specify filters and QoS. The sensor lesson's `client` object supplies these settings. See the client guide for version-specific sessions, credentials, TLS, timeouts and limits. |
| RabbitMQ client, `RabbitMqConfig` | The invoice launcher reads `application.rabbitmq`. Set host, port, virtual host and credentials for the target broker. Named publishers map to an exchange and routing key. Named subscriptions set queue, prefetch and concurrency. `eventBusBridge.publish` and `eventBusBridge.notify` connect those names to local topics. `maxPendingConfirms` and the millisecond connect, publish and shutdown timeouts bound the caller's work. |

[Broker options and defaults](../../../approok-mqtt-broker/src/main/java/com/approok/mqtt/broker/MqttBrokerConfig.java) · [Broker guide](../../../approok-mqtt-broker/README.md) · [MQTT client guide](../../../approok-mqtt/README.md) · [RabbitMQ profile](../../../approok-examples/src/main/resources/examples/rabbitmq/invoice.json) · [RabbitMQ lesson](../../../approok-examples/README.md#send-an-invoice-job-through-rabbitmq)

## Data providers and application-owned settings

Select the Maven adapter, construct its connection options and pass them to the provider. The sample JSON supplies only the values its launcher reads. For example, the S3 lesson accepts `port` and `bucket` and constructs the object storage connection in Java.

| Task | Where its settings live |
| --- | --- |
| Connect to SQL | Select the database-specific connection options and configure transaction behavior on the SQL operation. The individual adapter specifies the backend and driver. [SQL options](../../../providers/provider-core/src/main/java/com/approok/provider/core/sql/SQLConnectionOptions.java) · [Transactions](../../../providers/docs/sql-transactions.md) · [Backend fixtures](../../../providers/docs/sql-integration-tests.md) |
| Connect to DuckDB, H2, ClickHouse, CockroachDB or Cassandra | Add the optional adapter and use its Java connection and pool options. The adapter guide lists the driver URLs, database names and TLS settings. [Adapter setup](../../../providers/docs/data-source-providers.md#package-1-usage) |
| Query Google BigQuery | Add `provider-bigquery` and configure the project, dataset, location and Application Default Credentials. In 0.2.0, set the JVM property `approok.bigquery.jdbc.jar` to the copied Google JDBC all JAR. [Driver installation](../../../providers/provider-bigquery/README.md#install-the-jdbc-driver) · [Example JSON](../../../providers/provider-bigquery/examples/bigquery.json) |
| Query Snowflake | Add the optional `com.approok.provider:provider-snowflake:1.0.0` adapter explicitly. Supply JDBC options and pass the pool to the SQL builder. [Snowflake adapter](../../../providers/provider-snowflake/README.md#configuration) · [Example JSON](../../../providers/provider-snowflake/examples/snowflake.json) |
| Connect to MongoDB or Couchbase | Use the selected module's connection options. Couchbase also exposes operation timeouts. [MongoDB options](../../../providers/provider-mongodb/src/main/java/com/approok/provider/mongodb/MongoDbConnectionOptions.java) · [Couchbase options](../../../providers/provider-couchbase/src/main/java/com/approok/provider/couchbase/CouchBaseConnectionOptions.java) |
| Work with Redis, S3, Elasticsearch or local files | The lesson maps fixture settings to the provider. Follow the adapter guide for the full connection, authentication and resource options. [Redis](../../../providers/provider-redis/README.md) · [S3](../../../providers/provider-s3/README.md) · [Elasticsearch](../../../providers/provider-elasticsearch/README.md) · [Local filesystem launcher](../../../approok-examples/src/main/java/com/approok/examples/provider/LocalFileSystemExample.java) |
| Send mail, send TCP messages or stream files | Application code selects the transport configuration. The SMTP lesson's file sets message content. The TCP lesson's file supplies the port and message. [SMTP lesson](../../../approok-examples/README.md#send-and-verify-a-message-over-local-smtp) · [TCP input](../../../approok-examples/src/main/resources/examples/tcp/tcp.json) · [TCP streaming lesson](../../../approok-examples/README.md#stream-a-file-between-two-jvms-over-tcp) |
| Load translated messages | At startup, `langProviderConfig.FILE` configures the file language provider. Supply `lang` as a language tag, or use the JVM default locale with that provider. The file provider supports `sourcePath`, `langFiles`, `autoLoad` and `reloadAnnounceAddress`. [File language options](../../../approok-core/src/main/java/com/approok/core/lang/FileLangProviderConfig.java) · [Reload lesson](../../../approok-examples/README.md#load-and-reload-localized-messages) |

### MongoDB connection settings

The connection options default to TLS off. For a TLS endpoint, set `tls` to `true` and configure the trust material required by the deployment. Keep hostname verification enabled. Older configurations can use `ssl` for the same option. When both values are present, they must agree. The provider rejects a conflict before creating a client, regardless of setter order.

[MongoDB option implementation](../../../providers/provider-mongodb/src/main/java/com/approok/provider/mongodb/MongoDbConnectionOptions.java)

## Run the example

With the [examples classpath](README.md#run-your-first-configuration), run `java -cp "$exampleCp" com.approok.examples.mqtt.MqttBrokerExample`. The launcher reads `broker` for the embedded listener and `client` for a publisher and subscriber. It verifies the received temperature reading and prints `MQTT subscriber verified plant/sensor-07/temperature`. [MqttBrokerExample.java](../../../approok-examples/src/main/java/com/approok/examples/mqtt/MqttBrokerExample.java) · [Sensor JSON](../../../approok-examples/src/main/resources/examples/mqtt/loopback-sensor.json) · [MQTT lesson](../../../approok-examples/README.md#publish-a-sensor-reading-through-the-embedded-mqtt-broker)
