# How-to guides

Choose the result you want and follow the linked steps. For lessons that use `$exampleCp`, first [build the examples and set your classpath](../user-guide/first-application.md#build-and-run).

## Configure and run an application

- [Change the greeting and the worker count](configure-an-application.md)
- [Pass a custom startup file](configure-an-application.md#supply-your-own-file)
- [Load and reload localized messages](../../../approok-examples/README.md#load-and-reload-localized-messages)

## Send messages and process jobs

- [Request a quote and handle a rejection](request-a-quote.md)
- [Submit invoice jobs to a queue worker](../../../approok-examples/README.md#submit-jobs-to-a-queue-worker)
- [Publish an invoice job through RabbitMQ](../../../approok-examples/README.md#send-an-invoice-job-through-rabbitmq)
- [Recover a RabbitMQ delivery and inspect the dead-letter queue](../../../approok-examples/README.md#recover-an-unacknowledged-rabbitmq-invoice-and-inspect-the-dlq)
- [Deliver a sensor reading through the embedded MQTT broker](../../../approok-examples/README.md#publish-a-sensor-reading-through-the-embedded-mqtt-broker)
- [Send and verify an email over local SMTP](../../../approok-examples/README.md#send-and-verify-a-message-over-local-smtp)

## Expose and connect services

- [Serve your first HTTP route](serve-a-greeting.md)
- [Compare HTTP and HTTPS in the bundled example](../../../approok-examples/README.md#compare-http-and-https)
- [Bridge a WebSocket request to the EventBus](../../../approok-examples/README.md#bridge-websocket-requests-to-the-eventbus)
- [Route a request through a Gateway](../../../approok-examples/README.md#route-a-rest-request-through-the-gateway)
- [Fail over to a healthy Gateway backend](../../../approok-examples/README.md#fail-over-to-a-healthy-backend-and-restore-traffic)
- [Publish an OpenAPI document through the Gateway](../../../approok-examples/README.md#publish-api-documentation-through-a-gateway)
- [Stream a file between two JVMs over TCP](../../../approok-examples/README.md#stream-a-file-between-two-jvms-over-tcp)

## Store and query data

- [Query Google BigQuery with JDBC](../../../providers/provider-bigquery/README.md) using Application Default Credentials and a parameterized query.

- [Query stock held on another node](../../../approok-examples/README.md#query-a-distributed-cache)
- [Recover a cache after restart](../../../approok-examples/README.md#recover-a-persistent-cache-after-restart)
- [Publish and query an immutable snapshot](../../../approok-examples/README.md#publish-and-query-an-immutable-cache-snapshot)
- [Run a managed SQL transaction](../../../providers/docs/sql-transactions.md#managed-scope)
- [Claim an expiring key in Redis or Valkey](../../../approok-examples/README.md#claim-an-expiring-key-in-redis-or-valkey)
- [Upload and verify a multipart object in S3](../../../approok-examples/README.md#upload-and-verify-an-s3-multipart-object)

## Protect an endpoint

- [Sign in and call a protected REST endpoint](../../../approok-examples/README.md#sign-in-and-call-a-protected-rest-endpoint)
- [Give an OAuth client read access to the CRM API](../../../approok-examples/README.md#protect-the-crm-api-with-oauth-client-credentials)
- [Delegate access using Authorization Code and PKCE](../../../approok-examples/README.md#delegate-crm-access-with-authorization-code-and-pkce)

## Diagnose and test a service

- [Send AppRook and Netty logs to Log4j 2 through SLF4J](../../../approok-examples/README.md#send-approok-and-netty-logs-to-one-slf4j-backend)
- [Scrape counters with Prometheus](../../../approok-examples/README.md#scrape-approok-counters-with-prometheus)
- [Trace an invoice from the Gateway to its handler's log](../../../approok-examples/README.md#trace-an-invoice-from-the-gateway-to-its-eventbus-log)
- [Check liveness and readiness](../../../approok-examples/README.md#check-invoice-service-liveness-and-readiness)
- [Run the four-signal regression test](../../../approok-examples/README.md#run-the-regression-test-in-one-command)
- [Run a Management cluster smoke check](../../../approok-examples/management-demo.md#stop-or-run-a-smoke-check)

For other adapters and integrations, browse the [full examples catalog](../../../approok-examples/README.md).
