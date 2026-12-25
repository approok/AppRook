# AppRook Examples

Use JDK 21 or 25 and Maven. Each row links to an English guide with its run command, prerequisites and expected result. Launchers under `com.approok.examples` use the classpath in [Run from the command line](#run-from-the-command-line). The guides identify launchers that stay open or use an external service.

| Lesson | Main class suffix | What to observe |
| --- | --- | --- |
| [Hello World](#deploy-a-local-application) | `helloworld.HelloWorld` | The deployed runtime reports its application name and shuts down. |
| [JSON configuration](#change-configuration-and-rerun) | `configs.ConfiguredHelloApp` | The JSON initializer selects a profile and resolves an environment-backed greeting. |
| [Event loop](#schedule-context-work-and-timers) | `eventloop.EventLoopExample` | A worker result returns to the context and a canceled timer stays silent. |
| [Future composition](#combine-asynchronous-results) | `async.FutureCompositionExample` | A failed primary request distinguishes the completion rules of `all`, `any` and `join`. |
| [EventBus](#request-and-publish-on-the-eventbus) | `eventbus.EventBusExample` | One JSON request succeeds, one is rejected, and two topics receive one-way notices. |
| [Queue worker](#submit-jobs-to-a-queue-worker) | `queue.QueueWorkerExample` | The named worker acknowledges jobs and reports finished and failed counts. |
| [Local cache](#query-and-update-a-local-cache) | `cache.LocalCacheExample` | A typed inventory cache supports filtering, updates and removal by key expression. |
| [Cluster and distributed cache](#query-a-distributed-cache) | `cache.DistributedCacheExample` | HTTP discovery connects the client to a partitioned cache store for a row query and a scalar count. |
| [Persistent cache recovery](#recover-a-persistent-cache-after-restart) | `cache.PersistentCacheRecoveryExample` | A fresh JVM reopens a disk-backed cache and queries the original inventory after the writer stops. |
| [Persistent cache failover](#hand-off-a-persistent-cache-after-primary-failure) | `cache.PersistentCacheFailoverExample` | The elected primary rejects writes while recovering; the former primary returns and its pending writes reach the replica in order. |
| [Cache snapshots](#publish-and-query-an-immutable-cache-snapshot) | `cache.CacheSnapshotExample` | A READY snapshot returns row and distinct counts. Reloading rejects a superseded handle. |
| [REST over HTTP and HTTPS](#compare-http-and-https) | `web.RestExampleLauncher` | The same JSON API handles GET, POST and validation errors over both transports. |
| [WebSocket](#bridge-websocket-requests-to-the-eventbus) | `web.WebSocketEventBusExample` | A WebSocket text frame reaches a local EventBus consumer and returns a JSON quote. |
| [Gateway](#route-a-rest-request-through-the-gateway) | `gateway.GatewayExampleLauncher` | A discovered route appears in OpenAPI, serves a GET, and disappears after withdrawal. |
| [Gateway failover and recovery](#fail-over-to-a-healthy-backend-and-restore-traffic) | `gateway.GatewayFailoverExample` | Two backends share one route. The surviving backend serves the requests during shutdown, and the restarted backend receives traffic again. |
| [TCP](#exchange-a-tcp-message-and-reply) | `tcp.TcpExample` | A real TCP reply preserves the original message ID and echoes the payload. |
| [File stream](#stream-a-file-and-verify-the-result) | `stream.FileStreamExample` | The file providers transfer chunks and produce byte-for-byte output. |
| [TCP file stream](#stream-a-file-between-two-jvms-over-tcp) | `stream.TcpFileStreamExample` | Separate sender and receiver JVMs verify final delivery, byte equality and partial-file cleanup after a disconnect. |
| [RabbitMQ](#send-an-invoice-job-through-rabbitmq) | `rabbitmq.RabbitMqInvoiceExample` | EventBus submission returns a publisher confirm and a later processing notice. Requires a broker. |
| [RabbitMQ redelivery and DLQ](#recover-an-unacknowledged-rabbitmq-invoice-and-inspect-the-dlq) | `rabbitmq.RabbitMqRedeliveryExample` | A connection closes before ACK, the same invoice is redelivered without a second write, and an invalid invoice is dead-lettered. |
| [MQTT](#publish-a-sensor-reading-through-the-embedded-mqtt-broker) | `mqtt.MqttBrokerExample` | Separate clients publish and receive a JSON reading through a local MQTT 3.1.1 broker. |
| [MQTT 5 persistent session](#receive-an-offline-qos-1-message-with-mqtt-5) | `mqtt.MqttPersistentSessionExample` | An external broker queues a QoS 1 message while the subscriber is offline and delivers it after reconnect. |
| [SMTP delivery](#send-and-verify-a-message-over-local-smtp) | `mail.SmtpDeliveryExample` | AppRook sends a UTF-8 email to a local SMTP receiver and verifies its subject, body and message ID. |
| [Local filesystem](#write-and-read-a-file-through-the-local-filesystem-provider) | `provider.LocalFileSystemExample` | A provider write and read preserve the original UTF-8 bytes. |
| [Redis and Valkey](#claim-an-expiring-key-in-redis-or-valkey) | `provider.RedisValkeyExample` | The first conditional write preserves its value until the original TTL expires. Requires a local server. |
| [S3 multipart upload](#upload-and-verify-an-s3-multipart-object) | `provider.S3MultipartExample` | A binary file is uploaded in parts, downloaded and compared byte for byte. Requires a local S3-compatible bucket. |
| [Elasticsearch log search](#index-and-search-approok-logs-in-elasticsearch) | `provider.ElasticsearchLogSearchExample` | Four indexed log documents produce exactly two hits for an analyzed text query and a level filter. Requires a local Elasticsearch node. |
| [Language provider](#load-and-reload-localized-messages) | `lang.LanguageProviderExample` | English and Turkish messages resolve by locale. An edited catalog is reloaded. |
| [Auth and JWT](#sign-in-and-call-a-protected-rest-endpoint) | `auth.AuthExampleLauncher` | A signed token grants access to a role-protected API over verified HTTPS. |
| [OAuth CRM](#protect-the-crm-api-with-oauth-client-credentials) | `oauth.OAuthCrmApp` | Scope-checked access, browser authorization and Google sign-in and Calendar flows use separate JSON profiles. |
| [Encryption](#encrypt-and-decrypt-text) | `cipher.CipherExample` | The RSA example recovers the original UTF-8 text and bytes. |
| [TOTP](#generate-and-verify-totp-codes) | `auth.TotpExample` | The current six-digit time code succeeds and a one-digit variant fails. |
| [Console and file logging](#write-logs-to-the-console-and-a-file) | `log.LoggingExample` | The independent console and file filters accept different log levels. |
| [Shared SLF4J backend](#send-approok-and-netty-logs-to-one-slf4j-backend) | `log.Slf4jLoggingExample` | An AppRook warning and a Netty channel-read event reach the same Log4j 2 appender through SLF4J. |
| [OTLP log export](#find-a-log-service-record-in-loki) | `log.OtlpLoggingExample` | Log Service retains the original record and exports the approved representation to the Collector. |
| [Prometheus metrics](#scrape-approok-counters-with-prometheus) | `observability.PrometheusMetricsExample` | Successful and rejected invoice requests move the HTTP and EventBus counters. |
| [Tracing and health](#trace-an-invoice-from-the-gateway-to-its-eventbus-log) | `gateway.InvoiceTracingExample` | The same trace connects the gateway, REST service, remote EventBus worker and Log Service. |
| [Management](management-demo.md) | `management.ManagementDemoLauncher` | A ten-node demo generates HTTP, HTTPS, EventBus and TCP activity. Use `--smoke` for a self-terminating run. |

For the older manual test applications, including local TLS setup and required inputs, see the [companion launchers](../approok-test/README.md).

## Run in Eclipse

Import the repository with **File → Import → Maven → Existing Maven Projects** and include `approok-examples` and its AppRook dependencies. Set the project JDK to 25. Open the desired class and select **Run As → Java Application**. The configuration lessons load their bundled JSON when started without arguments. To pass arguments, use **Run Configurations → Arguments → Program arguments**.

## Run from the command line

Run these commands from the repository root in PowerShell. Use `:` as the classpath separator on macOS and Linux.

```powershell
mvn -pl approok-examples -am package
$exampleCp = 'approok-examples/target/classes;approok-examples/target/dependency/*'
java -cp $exampleCp com.approok.examples.helloworld.HelloWorld
java -cp $exampleCp com.approok.examples.web.RestExampleLauncher
```

Change the main class to select another lesson. Run service-based examples with the prerequisites in their guide.

## Deploy a local application

```powershell
java -cp $exampleCp com.approok.examples.helloworld.HelloWorld
```

`HelloWorld` creates an `EventBusApplication` with a small local runtime. `ExampleSupport.deploy` waits for the deployment callback before the launcher reads the application name. Look for `Hello from AppRook! Application: hello-world`. The launcher closes the runtime's event loops before it exits.

## Change configuration and rerun

The [ready-to-run JSON files](src/main/resources/examples) include two greeting profiles, queue concurrency and job settings, and alternate REST listener settings. The configuration-driven lessons accept `-c --f <path-to-config.json>` when experimenting with a file outside the packaged classpath.

```powershell
java -cp $exampleCp com.approok.examples.configs.ConfiguredHelloApp --profile demo
$env:APPROOK_EXAMPLE_AUDIENCE = 'team'
java -cp $exampleCp com.approok.examples.configs.ConfiguredHelloApp
java -cp $exampleCp com.approok.examples.queue.QueueWorkerExample -c --f approok-examples/src/main/resources/examples/queue/invoice-worker.json
```

Compare `hello-dev.json` and `hello-demo.json` to see AppRook runtime options under `appRookConfig` and application-owned settings under `application`. The development profile resolves `$ENV(APPROOK_EXAMPLE_AUDIENCE)` and the application falls back to `developer` when the variable is absent.

## Schedule context work and timers

```powershell
java -cp $exampleCp com.approok.examples.eventloop.EventLoopExample
```

Compare the thread names printed for context work and timers. The worker performs the calculation and posts its result back to the context. The launcher expects `Worker result: 42` and confirms the canceled timer stays silent. Keep blocking I/O off context callbacks.

## Combine asynchronous results

```powershell
java -cp $exampleCp com.approok.examples.async.FutureCompositionExample
```

The launcher settles two `Promise` objects in a fixed order. `Futures.all` reports the primary failure immediately. The fallback stays pending until the launcher completes it with a quote of 1500 cents, which `Futures.any` returns. `Futures.join` waits for both outcomes and records the primary failure at the first input's position in `causes()`. Aggregate completion does not cancel work still running.

## Request and publish on the EventBus

```powershell
java -cp $exampleCp com.approok.examples.eventbus.EventBusExample
```

Follow the request and reply callbacks to see a quote of 1500 cents and a rejected request. The audit and metrics notices use distinct topics since the standalone bus invokes one local handler per topic. The example removes its consumers during cleanup.

## Submit jobs to a queue worker

```powershell
java -cp $exampleCp com.approok.examples.queue.QueueWorkerExample
```

Wait for queue acknowledgement before reading the processing result. The bundled invoices produce two finished jobs and one failed job. Copy [invoice-worker.json](src/main/resources/examples/queue/invoice-worker.json), adjust concurrency or jobs, and run with `-c --f <path>` to see the effect.

The current standalone queue cleanup reports a `NullPointerException` on stderr after the job summary. The launcher exits with status `0`.

## Query and update a local cache

```powershell
java -cp $exampleCp com.approok.examples.cache.LocalCacheExample
```

The `stock` cache stores integer quantities. The low-stock filter returns `pencils=3`. The next write returns the previous quantity, updates the value to 8, then the key expression removes `pencils`. The final lookup prints `null`.

## Compare HTTP and HTTPS

`RestExampleLauncher` runs both transports and prints the negotiated TLS protocol for HTTPS. Pass `http` or `https` to run one transport. The listener binds to a port assigned by the OS on `127.0.0.1`. For HTTPS the launcher generates a temporary server certificate with JDK `keytool`, configures the AppRook client to trust that certificate and verify the host, and removes its temporary files on exit. The settings files use `endPointConfig.ssl` to select the transport.

| Request | Expected status |
| --- | --- |
| `GET /api/greetings?name=Ada%20Lovelace` | `200 OK` |
| `POST /api/greetings` with `{"name":"Grace Hopper"}` | `201 Created` |
| `POST /api/greetings` with `{}` | `400 Bad Request` |

## Bridge WebSocket requests to the EventBus

```powershell
java -cp $exampleCp com.approok.examples.web.WebSocketEventBusExample
```

The example starts an AppRook HTTPS listener on a temporary loopback port. The JDK WebSocket client upgrades at `/ws` over `wss://`, verifying the temporary certificate and hostname. The upgrade uses one in-memory Basic Auth identity with the `QUOTE_READER` role. The client then sends the following text frame.

```json
{"action":"REQUEST","topic":"example.invoice.quote","body":{"quantity":3}}
```

`WebSocketManager.createWebSocketConsumer` binds that topic to the local EventBus quote handler. The WebSocket returns `{"totalCents":1500}` before the launcher closes the connection and removes the temporary TLS material.

## Query a distributed cache

```powershell
java -cp $exampleCp com.approok.examples.cache.DistributedCacheExample
```

The launcher configures three AppRook runtimes in one JVM. Each has its own cluster connection on `127.0.0.1`. The launcher selects the ports for each run.

1. `discovery-server` starts HTTP discovery. The store and client use its URL to join the cluster.
2. `cache-store` creates the `stock` cache in `PARTITIONED` mode. `CacheGroup.nodeName("cache-store")` selects the store node. The store writes `pencils=3` and `notebooks=12`.
3. `cache-client` receives the cache descriptor as it joins. Its `query()` with `Q.val().lt(5)` runs on the store over the cluster TCP connection. The launcher checks for exactly one matching row from two stored entries and verifies that the client's local store is empty.
4. The same client submits the filter with `.count()` to `aggregate()`. The store returns the scalar value `1`. Use the scalar API when the caller needs a count alone.

Look for `Cache client queried pencils=3 and holds 0 local entries` and `Distributed cache example verified`. The launcher stops the three runtimes before exiting its JVM. A failed run exits with status `1`.

## Recover a persistent cache after restart

```powershell
java -cp $exampleCp com.approok.examples.cache.PersistentCacheRecoveryExample
```

Each node is the sole member of a local cluster and binds to OS-assigned loopback ports. Before deploying its node, each JVM calls `runtime.setCachePersistenceDirectory(storage.toString())` with the same journal directory. The example uses a `PARTITIONED` cache with a store group matching the node name. In-memory `LOCAL` caches have no journal.

1. The first JVM opens `stock`, writes `pencils=3` and `notebooks=12`, and waits for the application stop callback to release the journal. The launcher then waits for the process to exit and checks that its `.wal` file is non-empty.
2. The second JVM receives the same cluster name, store name, cache name and storage root. It registers the same cache with `createOrGetCache`, which restores the journal when opening the cache. The restart phase only queries the cache with `CacheQuery.all()`. The launcher sends the inventory values to the writer alone.
3. The launcher verifies both keys and quantities and confirms that the runtime node ID changed while the durable replication identity stayed the same. Look for `Persistent cache recovery verified across two JVMs`.

The printed run directory retains the journal and the logs from both processes. Every launcher run creates a fresh directory. For applications that reopen an existing journal, keep the storage root, cluster name, node name and cache name consistent. Wait for the stop callback before reusing a node's journal directory. See [cache persistence](../approok-core/docs/cache-persistence.md).

## Hand off a persistent cache after primary failure

```powershell
java -cp $exampleCp com.approok.examples.cache.PersistentCacheFailoverExample
```

The launcher starts HTTP discovery and three cache stores in separate child JVMs on loopback. Each store has its own data directory. The cache is `REPLICATED`, and `CacheGroup.attribute(...)` selects the three stores. Persistence is enabled with `AppRookConfig.setCachePersistenceDirectory(...)`.

1. The original primary writes `reserved` and `packed` for the same order. The fixture interrupts outbound writes on the primary's TCP connection to one replica while leaving its cluster membership intact. The backup receives `packed`, the isolated replica receives neither update, and the primary still has two entries in its durable replication outbox (the queue of operations awaiting replica receipts).
2. The launcher forcibly stops its original primary process and checks that the journal remains on disk. The backup becomes primary in a higher term. `isPrimaryReady()` remains false, and an attempted `put()` fails because the durable outbox still needs recovery. The attempted write leaves the original value in place.
3. The launcher restarts the former primary using the same cluster name, store name and data directory. Its runtime node ID changes and its durable replication identity is preserved. The replica's update listener receives `reserved` and then `packed`, the former primary's outbox drains, and the elected primary becomes ready.
4. A `put()` from the new primary returns `shipped` after replication succeeds. The launcher checks the final value on both replicas and the listener's full sequence `[reserved, packed, shipped]`.

Look for `Persistent cache failover verified: readiness gate, ordered outbox recovery and new write`. Every run chooses local ports and a fresh data directory. The launcher stops its child processes and leaves the printed run directory available for inspection. The process logs can contain connection-reset messages from the intentional crash and a readiness error during handoff. See [cache persistence](../approok-core/docs/cache-persistence.md) for the journal and durable identity settings.

## Publish and query an immutable cache snapshot

```powershell
java -cp $exampleCp com.approok.examples.cache.CacheSnapshotExample
```

Enable `CacheSnapshotPolicy` before deploying the store. The example calls `begin` with its own node ID and a new generation, publishes all three employment records, then waits for a `ReadySnapshot`. Two rows have the same `personId`. Clearing the source list leaves the READY view intact. The launcher checks `count() = 3` and `countDistinct("personId") = 2`.

The next `begin` uses the current ticket as a fence. The replacement generation has one distinct person and the old handle fails with `STALE`. The launcher invalidates its final ticket during cleanup. See [snapshot lifecycle and limits](../approok-core/docs/cache-snapshots.md) for remote ownership and recovery after a lost acknowledgement.

## Sign in and call a protected REST endpoint

```powershell
java -cp $exampleCp com.approok.examples.auth.AuthExampleLauncher
```

The launcher runs `AuthApplication` on `127.0.0.1` with a temporary RSA key and one in-memory user. The user's randomly generated password is verified against a PBKDF2 hash. The AppRook HTTP client trusts the temporary certificate and verifies the server name.

| Request | Expected result |
| --- | --- |
| `GET /auth/profile` with no token | `401 Unauthorized` |
| `POST /auth/login` with JSON fields `userName` and `password` | `200 OK` and a signed JWT in the `token` field |
| `GET /auth/profile` with `Authorization: Bearer <token>` | `200 OK` and the `userName` from the verified token |

The profile route requires the `PROFILE_READER` role. The router asks `AuthApplication` to validate the JWT over the local EventBus, then checks the role in the verified claims. The launcher verifies the profile identity without printing the password or token. Look for `Auth example verified` after the listener closes and the temporary key files are removed.

The [bundled settings](src/main/resources/examples/auth/auth.json) set the token lifetime in minutes and use port `0` to let the OS select a port. Pass `-c --f <path-to-config.json>` to load your own file.

## Protect the CRM API with OAuth Client Credentials

The [issuer config](src/main/resources/examples/oauth/crm-auth.json) starts an `OAuthAuthorizationServerApp`. The [API config](src/main/resources/examples/oauth/crm-api.json) starts the CRM `RestAPIApp` with scope rules for `/customers`. `OAuthCrmApp` supplies the example's customer handlers.

OAuth listeners support sequential HTTP/1.1 keep-alive. If a second request arrives on a connection before the first final response is written, the listener closes that connection. Use separate connections for concurrent requests.

Set `CRM_TLS_KEYSTORE` and `CRM_TLS_PASSWORD` to a PKCS#12 server identity valid for localhost. Set `CRM_SIGNING_KEYSTORE`, `CRM_SIGNING_ALIAS`, and `CRM_SIGNING_PASSWORD` for a 2048-bit or larger RSA signing key. Set `CRM_PARTNER_SECRET` to a generated client secret. The API JVM must trust the issuer certificate. For a local issuer certificate, set `CRM_ISSUER_TRUSTSTORE` and `CRM_ISSUER_TRUST_PASSWORD` to a PKCS#12 trust store containing that certificate.

With the classpath from the command-line setup above, run the following in two terminals.

```powershell
java -cp $exampleCp com.approok.examples.oauth.OAuthCrmApp -c --f approok-examples/src/main/resources/examples/oauth/crm-auth.json
java "-Djavax.net.ssl.trustStore=$env:CRM_ISSUER_TRUSTSTORE" "-Djavax.net.ssl.trustStorePassword=$env:CRM_ISSUER_TRUST_PASSWORD" -cp $exampleCp com.approok.examples.oauth.OAuthCrmApp -c --f approok-examples/src/main/resources/examples/oauth/crm-api.json
```

Request a token from `https://localhost:8443/oauth2/token` using HTTP Basic credentials for `crm-partner` and the form body `grant_type=client_credentials&scope=customers.read`. Send the returned access token as a Bearer token to the API on port 8444. `GET /customers` returns 200 and `POST /customers` returns 403. When using a Gateway, configure the API and Gateway to join the same cluster and configure the Gateway to trust the HTTPS backend. The same route policies apply at the REST service.

```powershell
mvn -pl approok-examples -am "-Dtest=OAuthCrmIntegrationTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

## Delegate CRM access with Authorization Code and PKCE

Use [crm-auth-code.json](src/main/resources/examples/oauth/crm-auth-code.json) for the issuer and the same [crm-api.json](src/main/resources/examples/oauth/crm-api.json) for the REST API. Use the issuer startup command above with `crm-auth-code.json`. Set `CRM_USER_PASSWORD_VERIFIER` to the encoded PBKDF2 verifier for the example user `ada`. AppRook can generate it with `SecureObject.pbkdf2(password).getValueAsString()`. Keep the user's password out of the JSON.

Register the OAuth client's exact HTTPS callback in `clients.crm-browser.redirectUris`. The example callback assumes the client application is listening on localhost port 9443. A client with a configured `secret` uses HTTP Basic at the token endpoint. A client without a `secret` sends its `client_id` in the token request.

1. The client generates a fresh PKCE verifier and `state`. It opens `/oauth2/authorize` with `response_type=code`, its client ID and callback, `scope=customers.read`, `state`, the SHA-256 challenge, and `code_challenge_method=S256`.
2. On the issuer's pages the user signs in and sees the requested scope. Approving sends the client back to its callback with `code`, `iss`, and `state`. Denying sends `error=access_denied`.
3. The client checks the issuer and state, then posts a form to `/oauth2/token` with `grant_type=authorization_code`, the code, its original `redirect_uri`, and the verifier. The access token identifies the user in `sub` and the OAuth client in `client_id`.
4. The same token returns 200 for `GET /customers` and 403 for `POST /customers`, including when routed through a Gateway.

Run one issuer instance for this example. Pending sign-ins and one-time codes live in that instance's memory. Codes expire after one minute. The integration test above covers the browser HTTP flow and both CRM request paths.

## Connect a user's Google Calendar

Start the issuer with the Authorization Code example above. Add `calendar.connect` and `calendar.write` to the issuer's scope list and to the Authorization Code client's allowed scopes. Request both scopes in a new AppRook user token. Access to the connection routes requires that user token. Configure each local user with a unique issuer subject.

Use [crm-google-calendar.json](src/main/resources/examples/oauth/crm-google-calendar.json) in place of the API config. Set `CRM_GOOGLE_CLIENT_ID` and `CRM_GOOGLE_CLIENT_SECRET` from a Google OAuth Web application. Register the exact HTTPS `googleCalendar.redirectUri` with Google. Use an application-private `CRM_OAUTH_STORAGE_FILE` and set `CRM_OAUTH_STORAGE_KEY` to a stable, securely generated 32-byte key encoded in Base64. Each file belongs to one application, issuer and Google client, and is opened by one running process at a time.

1. With the user's AppRook Bearer token, the browser application sends `POST /oauth/connections/google-calendar/authorize` to the CRM. Keep its Set-Cookie response in the same browser and navigate to the JSON `authorizationUrl`. Google asks the user to choose an account and grant offline access. The callback reports the connection status.
2. Send `POST /oauth/connections/google-calendar/events` with the same user's AppRook Bearer token and JSON fields `summary`, `start`, and `end`. Use RFC 3339 date-times with offsets. The service uses the connected user's primary Calendar and refreshes the Google access token when needed.
3. Send `DELETE /oauth/connections/google-calendar` to disable that user's connection and revoke its Google refresh token. If Google revocation fails, the API reports `disconnected_local_revocation_failed`. Local access stays disabled and a later `DELETE` retries the pending revocation, including after an application restart. Finish disconnecting before linking a different Google account.

The CRM integration test runs two independent Google accounts against an HTTPS fixture for the Google endpoints. It checks which account received each event, refresh-token rotation, revocation retry, and connection isolation across a restart.

## Sign in to the CRM with Google

Launch `OAuthCrmApp` with [crm-google-oidc.json](src/main/resources/examples/oauth/crm-google-oidc.json). Set `CRM_GOOGLE_LOGIN_CLIENT_ID` and `CRM_GOOGLE_LOGIN_CLIENT_SECRET` from a Google OAuth Web application. Register the exact HTTPS `redirectUri` shown in the config. Set `CRM_GOOGLE_ADA_SUB` and `CRM_GOOGLE_LINUS_SUB` to the respective Google account subjects. Under `application.oidcLogin.google.users`, each key is an existing CRM user ID and each value is the Google `sub` assigned to that user.

Open `https://localhost:8444/oidc/login/google` in the browser. After account selection, AppRook exchanges the authorization code, validates the signed ID token with keys from Google's fixed discovery document, and issues a secure CRM session cookie. The browser is redirected to `/oidc/session`, which returns that session's CRM `userId`. Sessions expire after 30 minutes and are held by one running CRM instance. The `/customers` API continues to use the configured resource-server bearer policy.

The integration test starts the CRM from JSON and uses a local HTTPS OIDC provider with two independent browser cookie stores. It checks user mapping, session isolation and rotation, and rejection of invalid identity tokens.

## Run the combined OAuth and Google CRM

Start [crm-combined-auth.json](src/main/resources/examples/oauth/crm-combined-auth.json) and [crm-combined-api.json](src/main/resources/examples/oauth/crm-combined-api.json) with the `OAuthCrmApp` commands above, using the combined filenames in place of `crm-auth.json` and `crm-api.json`. Set the same TLS, issuer, partner and Google variables listed above. Set `CRM_LINUS_PASSWORD_VERIFIER` for the second local Authorization Code user. The CRM uses a separate `CRM_BROWSER_CALENDAR_FILE` with its own Base64-encoded 32-byte `CRM_BROWSER_CALENDAR_KEY` for browser-session calendar links.

Register both HTTPS callback URLs from the API JSON with their corresponding Google Web OAuth clients. The `oidcLogin.google.users` entries map Google subjects to existing CRM user IDs. Enable the Calendar API for the Calendar OAuth project and allow the test accounts if the Google consent screen is in testing mode. If you use a custom `CRM_ISSUER_TRUSTSTORE` for the API process, include the trust anchors for both the local issuer and Google's public HTTPS endpoints.

1. In each browser profile, open `https://localhost:8444/crm` and choose **Google ile giriş**. The workspace shows the CRM user after Google redirects back.
2. Choose **Takvimi bağla** and grant access to the same Google account. The workspace reloads its connection status when Google returns.
3. Enter a meeting title and time, then choose **Toplantı oluştur**. Verify the meeting in the user's primary Google Calendar. **Bağlantıyı kaldır** disconnects the current user's Calendar.

The combined JSON enables `application.crmWorkspace` and sets the optional OIDC and Calendar `returnPath` values to `/crm`. When configured, callbacks navigate back to this same-origin path and the Calendar workspace can read its session-scoped connection status. The Google OAuth redirect URIs remain the two callback URLs in the config.

The issuer accepts both Client Credentials and Authorization Code + PKCE for `/customers`. The combined API opts into browser sessions for its Calendar mutations under `application.oauthConnections.browserSession`. The integration test covers both OAuth grants and two independent Google sign-in and Calendar flows over local HTTPS.

## Write logs to the console and a file

```powershell
java -cp $exampleCp com.approok.examples.log.LoggingExample
```

The example calls `Logger.debug`, `info`, `warn`, and `error` with four sample messages. Each output provider has its own list of allowed AppRook levels.

| AppRook level | Default console output | Default file output |
| --- | --- | --- |
| `DEBUG` | Filtered out | `INFO` |
| `INFO` | `INFO` | `INFO` |
| `WARNING` | `WARNING` | `WARNING` |
| `ERROR` | `ERROR` | `SEVERE` |

The file provider writes XML through Java Util Logging, so its `<level>` fields use Java's level names. The example checks the captured console output and the file's levels and messages. Look for `Console and file log output verified` and open the path printed after `Log file =`. Each run leaves its log in a separate temporary directory.

Copy the [bundled settings](src/main/resources/examples/log/logging.json), edit `consoleLevels` and `fileLevels`, and pass `-c --f <path-to-config.json>` to try different filters. Use uppercase AppRook level names. AppRook also applies its `wiDebug` environment setting when present.

## Send AppRook and Netty logs to one SLF4J backend

Use JDK 21 or 25 from the repository root. Copy runtime dependencies to a fresh directory so the classpath contains the selected SLF4J 2 API and Log4j 2 binding together.

```powershell
$slf4jDeps = Join-Path (Get-Location) 'approok-examples/target/slf4j-dependency'
mvn -pl approok-examples -am "-DoutputDirectory=$slf4jDeps" package
$slf4jCp = "approok-examples/target/classes;$slf4jDeps/*"
java -cp $slf4jCp com.approok.examples.log.Slf4jLoggingExample
```

`Logger.create().addLogOutputProvider(new Slf4jLogOutputProvider(...))` routes an AppRook `WARNING` record to SLF4J as `WARN`. The example checks that Netty selected SLF4J, then feeds `invoice-42` through an in-process `EmbeddedChannel`. Netty's `LoggingHandler` reports the actual channel read at its configured `ERROR` level.

The examples module uses `log4j-slf4j2-impl` to route both sources to Log4j 2. One in-memory appender receives the two logger categories under the lesson's temporary namespace. After closing and draining the AppRook adapter, the launcher checks the logger names, levels and messages. It prints an AppRook `WARN`, a Netty `ERROR` containing `READ: invoice-42`, and `Shared SLF4J backend verified in one Log4j 2 appender.`.

In an application, register the adapter with the AppRook logger that owns your records. Let your application choose its SLF4J 2 binding and backend settings. At shutdown, call `close()` followed by `awaitTermination` on a shutdown thread so accepted log records can finish.

## Find a Log Service record in Loki

Run Loki and the OpenTelemetry Collector in separate terminals. Use a scratch working directory for Loki, which stores its data under `./loki-data`. The supplied configs use local HTTP and were exercised with Loki 3.7.11 and Collector 0.166.0.

```powershell
loki-windows-amd64.exe -config.file=C:/path/to/approok-examples/src/main/resources/examples/log/loki-local.yaml
otelcol.exe --config=C:/path/to/approok-examples/src/main/resources/examples/log/otel-collector.yaml
```

After Loki's `http://127.0.0.1:3100/ready` endpoint returns 200, run the example from the repository root. It sends an HTTP request with a sample `traceparent`, writes the log through AppRook's EventBus, and verifies that Log Service still returns the cached record.

```powershell
java -cp $exampleCp com.approok.examples.log.OtlpLoggingExample
$query = '{service_name="approok-invoice-example"} | approok_event_name="invoice.import.started" | approok_log_level="INFO" | trace_id="4bf92f3577b34da6a3ce929d0e0e4736"'
(Invoke-RestMethod ('http://127.0.0.1:3100/loki/api/v1/query_range?query=' + [Uri]::EscapeDataString($query))).data.result | ConvertTo-Json -Depth 10
```

Expect `accepted=1` in the example, `Started the invoice import` in Loki, and `span_id=00f067aa0ba902b7` in the returned metadata. The trace and span IDs came from the caller's version `00` header. Applications can attach the same context with `Log.setTraceparent(...)` before `logger.log(log)`. AppRook's `trackingId` is a local Log Service search field.

The bundled example sets `exportPolicy` to `REWRITE`. Its invoice log contains a synthetic email address. `LoggerApplicationSpi.beforeExport` receives a detached record and replaces its external message before the OTLP approved message check. The `/allLogs` check still expects the full original message. Copy the example JSON, set `exportPolicy` to `REJECT`, and pass `-c --f <path>` to see `accepted=0, dropped=1` with a successful local query. Remove `exportPolicy` to run the example with only JSON routing and a fixed message. This setting selects the example's Java SPI implementation.

Set `loggerConfig.otlp` in a `LoggingApp` to enable the exporter at startup. The [example settings](src/main/resources/examples/log/logging-otlp.json) show the full ingestion URL, service name, and exact safe messages mapped to event names. Other messages appear as `[message omitted]` with severity and, when present, trace context. Audit logs, tracking IDs, source metadata, and exception details stay out of this output.

The optional output uses batches of up to 128 records, a 1,024-record queue, and a two-second request deadline. Records are dropped when the queue fills or a batch fails. `LoggerApplication.getOtlpLogExportStats()` reports acceptances, drops, and queue depth. With the Collector stopped, rerun the example to see `accepted=0, dropped=1` and a successful `GET /log/allLogs`.

### Attribute OTLP logs to an OAuth producer

Set the optional `loggerConfig.otlp.oauthClientServiceNames` map on the Log Service. Its keys are OAuth `client_id` values and its values are the `service.name` values you want to query in Loki.

```json
{
  "otlp": {
    "endpoint": "http://127.0.0.1:4318/v1/logs",
    "serviceName": "shared-log-service",
    "oauthClientServiceNames": {
      "invoice-client": "invoice-importer",
      "stock-client": "stock-worker"
    }
  }
}
```

Configure `endPointConfig.httpSecurityConfig.oauthResourceServer` on the HTTPS Log Service listener. Include `POST /log/addLog` in the route policy and require a write scope, such as `logs:write`. Each producer obtains a Client Credentials token for the Log Service's configured issuer and audience. The AppRook issuer signs `approok_grant_type=client_credentials` and uses the client ID as the token subject. It submits the existing log array and sends the token as `Authorization: Bearer`.

For a mapped client, the validated OAuth principal supplies the OTLP resource identity. Unmapped clients, tokens without the signed Client Credentials marker, user-delegated tokens, direct writes, and EventBus records use the configured fallback `serviceName`. Previously issued tokens still authorize requests and use the fallback until the producer obtains a marked token. Body fields such as `sourceName` and `sourceHost` are local log metadata. The resource server continues to reject unauthorized HTTP requests.

After each client writes a log, query Loki with `{service_name="invoice-importer"}` or `{service_name="stock-worker"}`. The output still applies the approved message policy and groups records for each service under their own OTLP resource.

## Scrape AppRook counters with Prometheus

The optional `com.approok:approok-observability` module starts a dedicated HTTP listener when an AppRook startup JSON sets `metricsConfig.enabled` to `true`. Add the module to your runtime classpath. The listener defaults to `127.0.0.1:9464` and serves `GET /metrics`. Use `host` and `port` to change the bind address. Bind on a private interface when the scraper runs on another host.

Use `eventBusTopics` to select the exact local consumer topics to expose. An empty or omitted list leaves the HTTP metrics enabled. HTTP series carry `listener_kind` and `listener_id`, with `status_code` on response counts. EventBus series carry `topic` and `consumer_id`. IDs identify a single listener lifetime or consumer registration. Calculate `rate` or `increase` for each series before aggregating across IDs. Duration counters are cumulative seconds.

Build the examples and start the [invoice example](src/main/resources/examples/observability/prometheus.json) from the repository root.

```powershell
java -cp $exampleCp com.approok.examples.observability.PrometheusMetricsExample
```

Start Prometheus in a second terminal using the [scrape config](src/main/resources/examples/observability/prometheus-scrape.yaml). Replace the invoice URL below with the printed `INVOICE_URL`.

```powershell
prometheus.exe --config.file=approok-examples/src/main/resources/examples/observability/prometheus-scrape.yaml --web.listen-address=127.0.0.1:9090 --storage.tsdb.path=approok-examples/target/prometheus-data
```

```powershell
$invoiceUrl = 'http://127.0.0.1:PORT/invoices/import'
curl.exe -i $invoiceUrl
curl.exe -i "$($invoiceUrl)?reject=true"
```

The successful and rejected invoices return HTTP 200 and 400, respectively. After a scrape, query `up{job="approok"}`, `approok_http_requests_total{listener_kind="application"}`, and `approok_eventbus_message_errors_total{topic="invoices.import"}`. Expect `1`, `2`, and `1` on a fresh example run. Press Enter in the example terminal to close both listeners.

## Trace an invoice from the gateway to its EventBus log

Add `com.approok:approok-observability` and its dependencies to the runtime classpath and set `tracingConfig.enabled` in AppRook startup JSON. `endpoint` defaults to `http://127.0.0.1:4318/v1/traces`, `serviceName` to the application name, and `sampleRatio` to `1.0` for new traces. The provider respects the sampled flag of a valid W3C version `00` parent. Configure the Log Service's `loggerConfig.otlp` separately to query correlated logs in Loki.

Start local Loki and Zipkin and run a Collector distribution that includes the Zipkin exporter with [otel-tracing.yaml](src/main/resources/examples/observability/otel-tracing.yaml). That config sends OTLP logs to Loki and spans to Zipkin. Use the [local Loki config](src/main/resources/examples/log/loki-local.yaml) and the default HTTP port `9411` on Zipkin.

```powershell
java -cp $exampleCp com.approok.examples.gateway.InvoiceTracingExample
```

The [invoice profile](src/main/resources/examples/observability/invoice-tracing.json) sends one request through Gateway, a separate HTTP node, and a remote EventBus consumer. It prints `APPROOK_TRACE_ID` and `APPROOK_LOG_SPAN_ID` after the Log Service finds the correlated record. Use the printed trace ID in Zipkin and filter Loki by the same ID.

```powershell
$traceId = 'PASTE_TRACE_ID'
Invoke-RestMethod "http://127.0.0.1:9411/api/v2/trace/$traceId"
$query = '{service_name="invoice-eventbus"} | approok_event_name="invoice.import.started" | trace_id="' + $traceId + '"'
(Invoke-RestMethod ('http://127.0.0.1:3100/loki/api/v1/query_range?query=' + [Uri]::EscapeDataString($query))).data.result
```

The EventBus receive span covers handler dispatch. AppRook carries the active traceparent on `runOnWorker`, `runOnContext`, and EventBus request reply callbacks. The logger fills in a missing traceparent when a record is written inside an active scope. HTTP span names use methods, and EventBus spans use a fixed operation name.

## Check invoice service liveness and readiness

Add `com.approok:approok-observability` to the runtime classpath and set `healthConfig.enabled` to `true` in the startup JSON. The probe listener defaults to `127.0.0.1:9465`. Use `host` and `port` to change the bind address and `timeoutMs` to set the context heartbeat deadline (250 ms by default).

- `GET /livez` checks whether the AppRook context event loop responds within the deadline.
- `GET /readyz` also requires deployment to finish, the configured application HTTP endpoint to be listening and accepting traffic, and a registered local consumer for each exact topic in `requiredEventBusTopics`. This list is optional. The OTLP Collector can be stopped while readiness stays up.

Both endpoints return HTTP 200 with `{"status":"UP"}` or HTTP 503 with `{"status":"DOWN"}`. Run the [health profile](src/main/resources/examples/observability/health-invoice.json) from the repository root and issue an invoice at the printed `INVOICE_URL`.

```powershell
java -cp $exampleCp com.approok.examples.observability.PrometheusMetricsExample -c --f approok-examples/src/main/resources/examples/observability/health-invoice.json
```

```powershell
curl.exe -i http://127.0.0.1:9465/livez
curl.exe -i http://127.0.0.1:9465/readyz
```

## Verify all four signals for one invoice

The [invoice observability profile](src/main/resources/examples/observability/invoice-observability.json) enables OTLP logs and traces for the Gateway → REST → EventBus example. It also enables three Prometheus scrape listeners and health probes for the HTTP service and the worker. The worker checks its local `invoices.import` consumer for readiness.

### Run the regression test in one command

Use PowerShell 7.2+, JDK 21 or 25, Maven, a local Collector binary with the Zipkin exporter, Loki, Prometheus, and a Zipkin server JAR. Put `otelcol`, `loki`, and `prometheus` on PATH or pass `-CollectorPath`, `-LokiPath`, and `-PrometheusPath` with the executable paths.

```powershell
pwsh -NoProfile -File ./approok-examples/scripts/test-invoice-observability.ps1 -ZipkinJar 'C:/tools/zipkin.jar'
```

The command builds the example, starts an isolated stack on loopback ports selected for that run, and sends one invoice. It verifies the three Prometheus counters before and after the request, the Zipkin parent chain, the matching Loki log, and both health endpoints on the HTTP service and EventBus worker before and after Collector stops. The script closes its processes on success or failure. It prints the run directory under `approok-examples/target/invoice-observability`, where it writes the service logs and, on success, `verification.json`. A failed check exits nonzero.

### Explore the same profile manually

Start Loki with [loki-local.yaml](src/main/resources/examples/log/loki-local.yaml), Zipkin on port 9411, and an OpenTelemetry Collector distribution with the Zipkin exporter using [otel-tracing.yaml](src/main/resources/examples/observability/otel-tracing.yaml). Start Prometheus with the [invoice scrape config](src/main/resources/examples/observability/invoice-observability-prometheus.yaml). Run these commands in separate terminals from the repository root and set `$zipkinJar` to the downloaded Zipkin JAR.

```powershell
loki-windows-amd64.exe -config.file=approok-examples/src/main/resources/examples/log/loki-local.yaml
java -jar $zipkinJar
otelcol.exe --config=approok-examples/src/main/resources/examples/observability/otel-tracing.yaml
prometheus.exe --config.file=approok-examples/src/main/resources/examples/observability/invoice-observability-prometheus.yaml --storage.tsdb.path=approok-examples/target/invoice-prometheus-data
```

```powershell
java -cp $exampleCp com.approok.examples.gateway.InvoiceTracingExample -c --f approok-examples/src/main/resources/examples/observability/invoice-observability.json
```

Wait for `INVOICE_URL` and for Prometheus to show all three jobs up. Query the three counters before pressing Enter. The first Enter sends one invoice through the Gateway. After the next scrape, each value should move from 0 to 1.

```promql
approok_http_requests_total{job="invoice-gateway",listener_kind="gateway"}
approok_http_requests_total{job="invoice-http",listener_kind="application"}
approok_eventbus_messages_received_total{job="invoice-eventbus",topic="invoices.import"}
```

Use the printed `APPROOK_TRACE_ID` for both Zipkin and Loki. The Loki log's `span_id` matches `APPROOK_LOG_SPAN_ID` and the EventBus span in Zipkin.

```powershell
$traceId = 'PASTE_TRACE_ID'
Invoke-RestMethod "http://127.0.0.1:9411/api/v2/trace/$traceId"
$query = '{service_name="invoice-eventbus"} | trace_id="' + $traceId + '" | approok_event_name="invoice.import.started"'
(Invoke-RestMethod ('http://127.0.0.1:3100/loki/api/v1/query_range?query=' + [Uri]::EscapeDataString($query))).data.result
```

Check `/livez` and `/readyz` on ports 9470 (HTTP service) and 9471 (EventBus worker). Both return HTTP 200 while the example is healthy. Press Enter again to stop the example and close the listeners.

### Inspect the invoice in Grafana

Keep the four backends and the invoice example from the [manual walkthrough](#explore-the-same-profile-manually) running. The [Grafana configuration](src/main/resources/examples/observability/grafana) provisions Prometheus on port 9090, Loki on 3100, and Zipkin on 9411. Use a local Grafana installation with the Zipkin data source available. The configuration was verified with Grafana OSS 13.1.3.

From the repository root, start a separate Grafana instance with its own data directory. Set the installation path in `$grafanaHome`.

```powershell
$grafanaHome = 'C:/tools/grafana'
$grafanaExample = (Resolve-Path 'approok-examples/src/main/resources/examples/observability/grafana').Path
$env:GF_PATHS_PROVISIONING = Join-Path $grafanaExample 'provisioning'
$env:APPROOK_GRAFANA_DASHBOARDS = Join-Path $grafanaExample 'dashboards'
$env:GF_PATHS_DATA = Join-Path (Get-Location) 'approok-examples/target/invoice-grafana'
New-Item -ItemType Directory -Path $env:GF_PATHS_DATA -Force | Out-Null
$env:GF_SERVER_HTTP_ADDR = '127.0.0.1'
& (Join-Path $grafanaHome 'bin/grafana.exe') server --homepath $grafanaHome
```

Sign in and open [AppRook Invoice Observability](http://127.0.0.1:3000/d/approok-invoice). On a fresh invoice run, the three counters start at `0` and reach `1` after the first Enter and a Prometheus scrape. In **Invoice import logs**, expand `Started the invoice import` and select **View Zipkin trace**. Grafana Explore opens the Zipkin trace with the Gateway, HTTP service, and EventBus spans. Its trace ID matches `APPROOK_TRACE_ID` from the example.

## Exchange a TCP message and reply

```powershell
java -cp $exampleCp com.approok.examples.tcp.TcpExample
```

`TCPServer` listens on `127.0.0.1`. The launcher reads the bound port from AppRook's TCP listener diagnostics and connects with `TCPClient`. The client writes a `TCPMessage` with a UTF-8 payload, and the server responds on the same connection with `replySuccess`. The client verifies the success status, the original message ID, and the echoed text.

With the bundled settings, the server prints `TCP server received = Hello, AppRook TCP!` and the client prints `TCP client received = Echo: Hello, AppRook TCP!`. The launcher closes both ends and prints `TCP request and reply verified`.

The [bundled settings](src/main/resources/examples/tcp/tcp.json) use port `0` to let the OS select a port. Copy the file, change `port` or `message`, and pass `-c --f <path-to-config.json>` to run it.

If a running demo on Windows holds the default dependency JARs open, package into a separate dependency directory and use it on the classpath.

```powershell
$tcpDeps = Join-Path (Get-Location) 'approok-examples/target/tcp-example-dependency'
mvn -pl approok-examples -am "-DoutputDirectory=$tcpDeps" package
$tcpCp = "approok-examples/target/classes;$tcpDeps/*"
java -cp $tcpCp com.approok.examples.tcp.TcpExample
```

## Stream a file and verify the result

```powershell
java -cp $exampleCp com.approok.examples.stream.FileStreamExample
```

`FileInputSource` reads a binary file one chunk at a time. The launcher wraps each chunk in a `ChainLink` and uses `Futures.join` to start the `FileOutputTarget` operation. It waits for each write before reading the next chunk. After both file providers close, `Files.mismatch` compares the source and destination byte for byte. The bundled settings transfer 24,593 bytes in four chunks and report `Stream transfer verified byte for byte`.

The launcher reports the byte and chunk counts and the verification result. Look for `destination.bin` and any generated `source.bin` in the newest `approok-file-stream-*` directory under the JVM temporary directory. The summary omits file paths.

Copy the [bundled settings](src/main/resources/examples/stream/file-stream.json) and pass `-c --f <path-to-config.json>` to change `chunkBytes` or add `sourceFile`. Use a positive chunk size in bytes. Relative source paths start at the working directory. Omitting `sourceFile` generates the sample, and the destination is a new file for every run.

## Stream a file between two JVMs over TCP

```powershell
java -cp $exampleCp com.approok.examples.stream.TcpFileStreamExample
```

The launcher starts a fresh sender and receiver JVM for each scenario. The receiver binds to an OS-assigned port on `127.0.0.1`. The sender reads a 12,305-byte binary sample through `FileChain` and sends each chunk through `SocketOutputTarget`. It uses Base64 so file bytes cannot introduce the TCP frame delimiter `<EOM>`. The receiver decodes each link before writing the original bytes through `FileOutputTarget`. The sample includes the delimiter bytes to exercise this path. Acknowledgement positions refer to the original file bytes.

1. **Complete transfer.** The receiver acknowledges each non-final link after writing it. It closes and moves the staging file into place before sending the final chain acknowledgement. The sender reports `Sender received final ACK for 12305 bytes`. The launcher compares `source.bin` and `received.bin` with `Files.mismatch`.
2. **Interrupted transfer.** The receiver closes the TCP connection after writing 8,192 bytes, before acknowledging the second link. The sender has received exactly one intermediate acknowledgement and exits with status `2`. The receiver removes its staging file. The launcher checks the sender's failure, the absence of a final acknowledgement, and the absence of both the destination and any staged file.

The launcher keeps the sample, completed transfers and per-process logs in an `approok-tcp-file-stream-*` directory under the JVM temporary directory. It reports transfer results without printing the directory path. The receiver chooses the destination locally and reports its listening port. The example uses plain TCP on loopback.

Each Stream connection accepts inbound serialized frames of up to 4 MiB (4,194,304 bytes) by default. The limit includes the payload, metadata, and message envelope. It excludes the TCP delimiter and TLS records. Set `setMaxFrameBytes(int)` on the `StreamServer` before listening, or on a `SocketOutputTarget` before initialization. Applications that use `StreamClient` directly can set it before connecting. A receiver closes the connection when a frame exceeds its limit. Choose a chunk size that leaves room for metadata and any Base64 expansion.

The launcher also transfers an empty file and checks its final acknowledgement at byte zero. To check compatibility with a previous build, supply its examples classpath. The launcher sends an empty file with the current sender to the previous receiver, then a non-empty file with the previous sender to the current receiver.

```powershell
$legacyCp = 'C:/path/to/previous/AppRook/approok-examples/target/classes;C:/path/to/previous/AppRook/approok-examples/target/dependency/*'
java "-Dapprook.stream.legacyClasspath=$legacyCp" -cp $exampleCp com.approok.examples.stream.TcpFileStreamExample
```

To run the two roles yourself, use the same classpath in two terminals. In the receiver terminal, choose a new destination in an existing directory.

```powershell
java -cp $exampleCp com.approok.examples.stream.TcpFileStreamReceiver 0 'C:/temp/received.bin'
```

Use the printed port in the sender terminal and pass a small input file. The receiver waits up to 30 seconds for the transfer after printing its port.

```powershell
$receiverPort = 54001 # Replace with the printed port.
java -cp $exampleCp com.approok.examples.stream.TcpFileStreamSender $receiverPort 'C:/temp/source.bin'
```

Start a fresh receiver with `--interrupt` and a new destination to replay the disconnect. Use a source larger than 8,192 bytes, such as the launcher's sample.

## Route a REST request through the gateway

```powershell
java -cp $exampleCp com.approok.examples.gateway.GatewayExampleLauncher
```

The launcher starts three AppRook runtimes on loopback in one JVM. HTTP discovery coordinates cluster membership. The orders service advertises `GET /orders/status` in its route catalog, and the gateway learns that route through the cluster connection.

The client sends `GET /api/orders/status?orderId=order-42` to the gateway. The gateway removes its `/api` prefix and forwards the request and query parameter to the orders service. The launcher checks for `200 OK` and the JSON response `{"service":"orders","orderId":"order-42","status":"ready"}`. It checks the GET operation in `/openapi.json` and opens the read-only Swagger UI route.

The REST service then calls `removeRouteAsync("order-status")` and waits for completion. The gateway may briefly return `503` while it receives the revised catalog. The launcher waits for `404` and confirms the OpenAPI document no longer lists the path. The gateway and service stay running during both checks. The launcher stops all three runtimes and prints `Gateway request and REST response verified` before exiting.

Copy the [bundled settings](src/main/resources/examples/gateway/gateway.json), change `orderId`, and pass `-c --f <path-to-config.json>` to verify another request.

### Publish API documentation through a Gateway

Attach a `ChannelDocument` to a REST route with `.document(doc, true)` to include the operation in Gateway publication. The [REST example](src/main/java/com/approok/examples/web/RestExampleLauncher.java) shows the same builder and `.exception(...)` mapping with local documentation. Use these settings on a Gateway configured through AppRook application JSON.

```json
{
  "gatewayConfig": {
    "openApiEnabled": true,
    "swaggerUiEnabled": true
  }
}
```

The Gateway serves `GET /openapi.json` and read-only Swagger UI at `/swagger-ui/` on its HTTP listener. Both settings default to `false`. Published API paths include the configured Gateway and REST service prefixes.

## Fail over to a healthy backend and restore traffic

```powershell
java -cp $exampleCp com.approok.examples.gateway.GatewayFailoverExample
```

The launcher starts HTTP discovery, a gateway, and two orders backends in one JVM using local ports. Each backend advertises `GET /orders/status` and includes its name in the JSON response. The client makes every request to the same gateway URL and checks for HTTP 200, the original order ID, and the serving backend.

1. **Baseline.** Wait for both route catalogs and send requests until both `orders-a` and `orders-b` have returned a successful response.
2. **Failover.** Call `webServer().stopGracefully()` on `orders-a` to withdraw its route and drain pending requests before closing its listener. A direct TCP connection must be refused. The gateway must list only `orders-b` as a candidate and return 12 consecutive successful responses from it.
3. **Recovery.** Call `initEndPoint` to rebind `orders-a` on its original HTTP port while its cluster connection stays up. When the gateway receives the restored route catalog, the launcher verifies that both backends answer again.

This example illustrates planned HTTP listener shutdown and restart. All three checks use the same running gateway and route. Look for the baseline, failover, and recovery messages followed by `Gateway failover and recovery verified.` Copy the [bundled gateway settings](src/main/resources/examples/gateway/gateway.json), change `orderId`, and use `-c --f <path>` to test forwarding a different value.

## Write and read a file through the local filesystem provider

```powershell
java -cp $exampleCp com.approok.examples.provider.LocalFileSystemExample
```

The launcher encodes `content` as UTF-8, then calls `LocalFileSystemProvider.writeFile` and `readFile` on `message.txt` in a new temporary directory. It compares the stored bytes to the original bytes and prints `Local filesystem round trip verified byte for byte`. You can open the retained file at the printed path.

These provider methods perform blocking I/O on the calling thread. The write creates the file or truncates it before replacing its contents, and the read returns the entire file as a byte array. Each run of the lesson creates a fresh destination.

Copy the [bundled settings](src/main/resources/examples/provider/local-filesystem.json), change `content`, and pass `-c --f <path-to-config.json>` to try another string, including an empty string.

## Claim an expiring key in Redis or Valkey

Start either Redis or Valkey on loopback before running the lesson. The bundled [redis-valkey.json](src/main/resources/examples/provider/redis-valkey.json) uses port `6379`. Use the server command for the engine you have installed.

```powershell
redis-server --bind 127.0.0.1 --port 6379
# Or use Valkey
valkey-server --bind 127.0.0.1 --port 6379
```

In another terminal, build the examples and set `$exampleCp` as shown in [Run from the command line](#run-from-the-command-line).

```powershell
java -cp $exampleCp com.approok.examples.provider.RedisValkeyExample
```

For a different port, copy the bundled JSON, change `port`, and pass `-c --f <path>`. The lesson uses plain TCP on `127.0.0.1`. For a local server with authentication enabled, set `APPROOK_KV_PASSWORD` in the launcher's environment and set `APPROOK_KV_USERNAME` if using a named ACL user.

`RedisKeyValueProvider.open` connects to either engine. Each run generates a unique key under `approok:example:claim:`. The first `putIfAbsent` writes a value with a three-second TTL. The second tries a different value and a thirty-second TTL. The launcher checks that the first write succeeds, the second is rejected, and `get` still returns the first value. It polls until `get` returns empty around the original TTL, with up to two seconds of extra time for observation. Redis or Valkey releases the key through expiration, then the launcher closes its own connection.

Look for `First putIfAbsent accepted, second rejected, and first value preserved.` followed by `Key expired after its original three-second TTL and get returned empty.`.

## Upload and verify an S3 multipart object

Use a disposable, unversioned bucket on a local S3-compatible server. The bundled [s3-multipart.json](src/main/resources/examples/provider/s3-multipart.json) uses `approok-examples` at `http://127.0.0.1:8333`. Set `AWS_ACCESS_KEY_ID` and `AWS_SECRET_ACCESS_KEY` in the launcher's environment to credentials that can upload, read, delete and abort multipart uploads in that bucket.

To start a local fixture, unpack a [SeaweedFS release](https://github.com/seaweedfs/seaweedfs/releases) and put `weed` on your PATH. Set the same test credentials in the server terminal before running these commands from the repository root.

```powershell
New-Item -ItemType Directory -Force approok-examples/target/s3-demo | Out-Null
weed mini -ip=127.0.0.1 -ip.bind=127.0.0.1 -dir=approok-examples/target/s3-demo -bucket=approok-examples -s3.port=8333
```

In a second terminal, build the examples and set `$exampleCp` as shown in [Run from the command line](#run-from-the-command-line).

```powershell
java -cp $exampleCp com.approok.examples.provider.S3MultipartExample
```

The launcher generates a 10,493,952-byte binary file and starts a multipart upload with `beginMultipartUpload`. It stages two 5 MiB parts and an 8 KiB tail, reusing one temporary part file after each `uploadPart` acknowledgment. `complete` publishes the object, then `get` downloads it and `Files.mismatch` compares all bytes. Look for three `Uploaded part` messages and `S3 multipart verified: 3 parts, 10493952 bytes, files match byte for byte.`.

Copy the bundled JSON and pass `-c --f <path>` to change the bucket or port. Add a `source` path to use your own regular file. Relative paths are resolved from the launcher's working directory. Keep the source unchanged while the example runs. With the lesson's fixed 5 MiB part size, choose a file larger than 5 MiB and at most 50,000 MiB. Each network operation uses the examples' ten-second wait. See [Amazon S3 multipart upload limits](https://docs.aws.amazon.com/AmazonS3/latest/userguide/qfacts.html).

The launcher uses a unique key for each run. It attempts to abort any unfinished upload and delete the test key even when an operation fails. Deleting the key also covers a completion that reaches the server before its acknowledgment reaches the launcher. The launcher closes the provider and removes its temporary files. The configured source file is preserved.

## Index and search AppRook logs in Elasticsearch

Use a disposable Elasticsearch node listening for authenticated HTTP requests on `127.0.0.1`. The bundled [elasticsearch.json](src/main/resources/examples/provider/elasticsearch.json) uses port `9200`. Set `ES_PASSWORD` in the launcher's environment and set `ES_USER` if the test user is different from `elastic`. The user needs index creation, document indexing, search, and index deletion permissions for `approok-example-logs-*`.

For a standalone fixture on Windows, unpack a fresh [Elasticsearch ZIP distribution](https://www.elastic.co/guide/en/elasticsearch/reference/8.19/zip-windows.html). Set `ES_PASSWORD` to a disposable password in the server terminal, then run these commands from the extracted directory. This configuration keeps authentication enabled and binds the fixture to loopback.

```powershell
$env:ES_PASSWORD | .\bin\elasticsearch-keystore.bat add -x -f bootstrap.password
.\bin\elasticsearch.bat '-Enetwork.host=127.0.0.1' '-Ediscovery.type=single-node' '-Ehttp.port=9200' '-Expack.security.autoconfiguration.enabled=false' '-Expack.security.http.ssl.enabled=false'
```

In a second terminal, set the same `ES_PASSWORD`, then build the examples and set `$exampleCp` as shown in [Run from the command line](#run-from-the-command-line).

```powershell
java -cp $exampleCp com.approok.examples.provider.ElasticsearchLogSearchExample
```

`ElasticsearchLogSearchProvider` creates a unique index with the AppRook log mapping. The launcher converts four `Log` records with `toJson()` and waits for each `index` callback, which acknowledges search visibility. It searches for both words in `payment GATEWAY` and filters to `ERROR`. The matching `INFO` record and the `ERROR` record about the payment ledger are excluded.

Look for `Elasticsearch search verified: [payment-timeout, payment-retry] from four indexed log documents.` The exact ID comparison also verifies newest-first order. To use a different port, copy the JSON, change `port`, and pass `-c --f <path>`.

The launcher closes the AppRook provider before deleting the index it generated. Cleanup uses Elasticsearch's [delete index API](https://www.elastic.co/guide/en/elasticsearch/reference/8.19/indices-delete-index.html), including when a search or verification fails.

## Load and reload localized messages

```powershell
java -cp $exampleCp com.approok.examples.lang.LanguageProviderExample
```

`FileLangProvider` loads UTF-8 JSON from [en-US.lng](src/main/resources/examples/lang/en-US.lng) and [tr-TR.lng](src/main/resources/examples/lang/tr-TR.lng). The file names select the locales. The nested `messages` object gives the greeting its `messages.welcome` key. The provider fills the `%s` placeholder with the configured recipient.

The launcher verifies the default and explicit locale lookups. The default settings produce `Welcome, Ada!` in English and `Hoş geldiniz, Ada!` in Turkish. A French lookup for the same key returns `[fr_FR] messages.welcome`. The launcher edits a temporary copy of the English catalog, calls `reload()`, and verifies `Welcome back, Ada!` before removing the temporary files.

Copy the [bundled settings](src/main/resources/examples/lang/language.json), change `recipient`, and pass `-c --f <path-to-config.json>` to format the messages with another name.

## Encrypt and decrypt text

```powershell
java -cp $exampleCp com.approok.examples.cipher.CipherExample
```

The launcher generates a fresh 2048-bit RSA key pair in memory and initializes AppRook's `Cipher` with `RSA/ECB/OAEPWithSHA-256AndMGF1Padding`. It encodes the text as UTF-8, calls `encryptWithPublicKey`, and prints the ciphertext in Base64 so it can be displayed as text.

The launcher decodes the Base64 string and calls `Cipher.decrypt` with the configured private key. It compares the recovered bytes and decoded UTF-8 text with the input. Look for `Cipher round trip verified byte for byte`. Each run generates a new key pair and ciphertext.

Copy the [bundled settings](src/main/resources/examples/cipher/cipher.json), set `text` to a non-empty string, and pass `-c --f <path-to-config.json>` to try another message.

## Generate and verify TOTP codes

```powershell
java -cp $exampleCp com.approok.examples.auth.TotpExample
```

`UtilOTP.generateSecretKey()` creates a fresh Base32 secret in memory. `UtilOTP.getOTPCode()` produces a six-digit string for the current 30-second step, preserving leading zeros. The example recomputes the expected code from the secret on each verification and compares it with the submitted string.

The invalid submission changes the final digit of the generated code, so it still has six digits. If the time step changes during the checks, the launcher generates a fresh code and repeats both checks. The console reports `Correct TOTP code accepted` and `Incorrect TOTP code rejected`.

## Send an invoice job through RabbitMQ

The example uses a real AMQP 0-9-1 broker. Import the [sample topology](src/main/resources/examples/rabbitmq/definitions.json) into a development broker. It defines a dedicated vhost, persistent job routing and a dead-letter queue. Grant your development account permission to publish to `billing.jobs` and consume from `billing.invoice.create`. The commands below prompt for the account on your local test broker. Its password stays out of the command history.

```powershell
rabbitmqctl import_definitions approok-examples/src/main/resources/examples/rabbitmq/definitions.json
$brokerAccount = Get-Credential -Message 'Local RabbitMQ development account'
$env:RABBITMQ_HOST = '127.0.0.1'
$env:RABBITMQ_USER = $brokerAccount.UserName
$env:RABBITMQ_PASSWORD = $brokerAccount.GetNetworkCredential().Password
rabbitmqctl set_permissions -p approok-invoices $env:RABBITMQ_USER '.*' '.*' '.*'
mvn -pl approok-examples -am package
$exampleCp = 'approok-examples/target/classes;approok-examples/target/dependency/*'
java -cp $exampleCp com.approok.examples.rabbitmq.RabbitMqInvoiceExample
```

The launcher sends an EventBus request to the configured submit address. The bridge replies with a RabbitMQ receipt after a publisher confirm. The worker then processes the invoice and the bridge publishes a separate EventBus notification. The launcher checks both responses against the same invoice ID.

Copy [invoice.json](src/main/resources/examples/rabbitmq/invoice.json) and pass `-c --f <path-to-config.json>` to change the broker or addresses. Under `application.rabbitmq.eventBusBridge`, `publish` maps an EventBus address to a RabbitMQ publisher alias and a JSON string field for the stable message ID. The default field is `messageId`. `notify` maps a RabbitMQ subscription alias to an EventBus notification address. The invoice example uses `billing.invoice.submit` and `billing.invoice.processed`. Saved invoice configs without the bridge block use the bundled mappings. For TLS, set `tls.enabled` and optionally supply `tls.caFile` for a private PEM CA bundle. TLS verifies the broker hostname.

After `RabbitMqClient.start()`, pass the bridge settings and a map of subscription names to processing handlers to `RabbitMqEventBusBridge.start(...)`. To submit work, call `eventBus.requestNoneQueue(address, json, replyHandler)`. A successful reply carries `messageId`, `exchange` and `routingKey`. In a cluster, the EventBus request timeout should cover the broker publish timeout. The bridge reserves each request address on its local node until `closeAsync()` releases it.

A successful processing Future acknowledges the RabbitMQ delivery. A non-null result also sends a best-effort EventBus notice with `messageId`, `exchange`, `routingKey`, `redelivered` and the handler's JSON under `result`. A failed processing Future uses the broker dead-letter policy. A successful Future with a null result lets an idempotent handler suppress repeat notices. Keep request and notification addresses separate. The bridge reserves the `$rabbitmqNotification` field to prevent notices from being sent back to RabbitMQ through another bridge. Await the bridge's `closeAsync()` before closing the shared broker client and then the AppRook context.

Applications add `com.approok:approok-rabbitmq` explicitly. For direct access use `RabbitMqClient.create(app, RabbitMqConfig.of(app.appConfig().getJsonObject("rabbitmq")))` or `RabbitMqConfig.builder()`. Give each job a stable ID and make business writes idempotent across redeliveries.

`publish(name, message)` waits for the broker confirmation of a routed message. `RabbitMqPublishException.reason()` distinguishes a mandatory return, negative confirmation, capacity rejection, unavailability before sending and an unknown result after a send attempt. The client restores subscriptions after network recovery. Each recovered consumer has a fresh concurrency window. A handler from the lost connection may still finish its business work, so stable message IDs also protect against overlapping attempts. Callers decide whether to retry an unknown publication with the same message ID.

Use the explicit integration test command against a disposable broker. Its account needs topology permissions in the default vhost. Set `RABBITMQ_TEST_HOST`, `RABBITMQ_TEST_PORT`, `RABBITMQ_TEST_USER` and `RABBITMQ_TEST_PASSWORD` for a different endpoint or account. The optional TLS case expects `RABBITMQ_TEST_TLS_PORT` and `RABBITMQ_TEST_TLS_CA`, with a broker certificate valid for `localhost` only.

```powershell
mvn -pl approok-rabbitmq -am '-Dtest=RabbitMqInvoiceIT' '-Dsurefire.failIfNoSpecifiedTests=false' test
```

## Recover an unacknowledged RabbitMQ invoice and inspect the DLQ

Start a local RabbitMQ broker. The bundled [redelivery.json](src/main/resources/examples/rabbitmq/redelivery.json) connects to `127.0.0.1:5672` in the `/` virtual host. Both the launcher and broker default to the local `guest` account. Set `RABBITMQ_USER` and `RABBITMQ_PASSWORD` to use a different account. The account needs permission to create and delete the lesson's queues and to publish and consume in the selected virtual host. Copy the JSON, edit `port` or `virtualHost`, and pass `-c --f <path>` to use different settings.

From the repository root, build the examples and set `$exampleCp` as shown in [Run from the command line](#run-from-the-command-line).

```powershell
java -cp $exampleCp com.approok.examples.rabbitmq.RabbitMqRedeliveryExample
```

1. The sample declares a unique work queue and dead-letter queue (DLQ). The work queue sends rejected messages to the DLQ through RabbitMQ's default exchange.
2. The launcher publishes one valid invoice with a stable `messageId` and waits for its publisher confirm. The first consumer inserts the invoice using `putIfAbsent` and leaves its handler Future pending. The launcher closes that consumer's connection with a short drain deadline, so the delivery is still unacknowledged when the connection closes.
3. A consumer on a separate connection receives the same `messageId` with `redelivered=true`. Its conditional write finds the existing record and its successful Future acknowledges the delivery. The ledger remains in memory across the connection change.
4. The launcher sends an invoice with a zero amount. The handler returns a failed Future, and RabbitMQ routes the message to the DLQ. The launcher reads its original ID and body and checks the broker's `x-first-death-reason` is `rejected` and `x-first-death-queue` names the work queue.

Look for matching IDs on the first delivery and redelivery lines, a separate DLQ line, and `RabbitMQ redelivery and DLQ verified with exactly one invoice record.` The launcher verifies that both queues are empty, then deletes them. The example uses an in-memory ledger to isolate a connection failure and demonstrate an idempotent business write.

## Send and verify a message over local SMTP

```powershell
java -cp $exampleCp com.approok.examples.mail.SmtpDeliveryExample
```

The example starts a one-message SMTP receiver on an OS-assigned port at `127.0.0.1`. It configures `SMTPProvider` for that endpoint and uses `MailTarget.addTo` with a reserved `example.invalid` address. The receiver accepts the SMTP envelope, captures `DATA` and removes SMTP dot stuffing.

The launcher parses the captured MIME message and compares its decoded subject, UTF-8 plain-text body and message ID with the values from the send. The bundled message includes a Turkish subject and body text, plus a body line beginning with a dot. The comparison accepts SMTP line-ending normalization and one transport-added final newline. Look for `SMTP subject verified` and `SMTP body and message ID verified`.

Copy [smtp.json](src/main/resources/examples/mail/smtp.json), change the single-line `subject` or multiline `body`, and pass `-c --f <path>`. The launcher trims surrounding ASCII whitespace from the subject before sending. The example uses plain SMTP on loopback and closes the receiver when it finishes.

## Management reference cluster

Run the [Management demo](management-demo.md) to start ten local nodes, including five REST services and the live Management console. The launcher continuously generates gateway HTTP, verified HTTPS, remote EventBus, and application TCP traffic.

## Publish a sensor reading through the embedded MQTT broker

```powershell
java -cp $exampleCp com.approok.examples.mqtt.MqttBrokerExample
```

The [bundled settings](src/main/resources/examples/mqtt/loopback-sensor.json) bind the broker to a loopback port selected by the OS. One client waits for SUBACK on the exact sensor topic. A second client publishes the JSON reading. The launcher checks the topic, QoS and payload bytes at the subscriber, cancels the subscription, and closes both clients before stopping the broker.

The local broker uses MQTT 3.1.1, a clean session, exact-topic subscriptions and QoS 0. The QoS 0 receipt records the client send outcome. The separate subscriber is the evidence of delivery. Look for `MQTT subscriber verified plant/sensor-07/temperature` followed by the JSON reading.

Copy the settings and pass `-c --f <path>` to try another matching publisher topic and subscriber filter. See the [MQTT client guide](../approok-mqtt/README.md) for MQTT 5, TLS and QoS 1 with an external broker.

## Receive an offline QoS 1 message with MQTT 5

Start an MQTT 5 broker on loopback with anonymous access for this local example. With [Mosquitto](https://mosquitto.org/download/), run this in a separate terminal.

```powershell
mosquitto -p 1883
```

From the repository root, build with JDK 21 or 25 and set `$exampleCp` as shown in [Run from the command line](#run-from-the-command-line).

```powershell
java -cp $exampleCp com.approok.examples.mqtt.MqttPersistentSessionExample
```

1. The subscriber connects with `cleanStart=true` and `sessionExpirySeconds=60`. It waits for SUBACK on a unique QoS 1 topic, then calls `closeAsync()` to disconnect while preserving the broker subscription.
2. A separate connected publisher sends one QoS 1 message with `retain=false` while the subscriber is offline. The launcher waits for the broker's MQTT 5 PUBACK before it starts the replacement subscriber.
3. The replacement registers its handler before connecting with the original client ID, `cleanStart=false` and the same expiry. The launcher checks that the queued delivery has QoS 1, the same topic, and the original payload bytes. It unsubscribes after verification and closes the client.

Look for `MQTT 5 persistent session verified: the offline QoS 1 message arrived after reconnect.` The broker stays running throughout the exercise. The [bundled settings](src/main/resources/examples/mqtt/persistent-session.json) use `127.0.0.1:1883`. To use a different port, copy the JSON, set `port`, and pass `-c --f <path>`.

The shaded HiveMQ transport may print a `sun.misc.Unsafe` deprecation warning on JDK 25. A successful run prints the verification message and exits with status 0.
