# API Reference

Use these pages to look up a Java contract or an HTTP response. Entries marked *source Javadoc* open the documented type in the source tree. For accepted JSON keys and defaults, use [Configs](../configs/README.md).

## Core Java APIs

- Application base and deployment. [AppRookApplication migration](application-base.md) · [Lifecycle Javadoc](../../../approok-core/src/main/java/com/approok/core/app/WiApplication.java)
- [Context](../../../approok-core/src/main/java/com/approok/core/Context.java) — context callbacks, workers and timers (*source Javadoc*).
- [Future](../../../approok-core/src/main/java/com/approok/core/async/Future.java) and [Promise](../../../approok-core/src/main/java/com/approok/core/async/Promise.java) — asynchronous results and completion (*source Javadoc*).

## Cluster transport API

- [Deployment security profile](../../../approok-core/src/main/java/com/approok/core/app/SecurityProfile.java) and [CommunicationSpiConfig](../../../approok-core/src/main/java/com/approok/core/socket/spi/CommunicationSpiConfig.java) — profile selection, inbound frame sizes and registered message types (*source Javadoc*).
- [DiscoveryConfig](../../../approok-core/src/main/java/com/approok/core/cluster/discovery/DiscoveryConfig.java) and [TcpMemoryBudget.Settings](../../../approok-core/src/main/java/com/approok/core/socket/tcp/TcpMemoryBudget.java) — Discovery settings, shared TCP memory and the Discovery reserve (*source Javadoc*).
- [Network settings and examples](../configs/network.md#inbound-frame-limits-and-memory) — JSON paths, budgets and scope.

## Messaging APIs

- [EventBus request/reply](eventbus-request-reply.md) — registration, callback timing, terminal replies and cleanup.
- [QueueWorker](../../../approok-core/src/main/java/com/approok/core/worker/QueueWorker.java) — queue processing (*source Javadoc*).
- [MQTT client](../../../approok-mqtt/src/main/java/com/approok/mqtt/MqttClient.java) and [RabbitMQ client](../../../approok-rabbitmq/src/main/java/com/approok/rabbitmq/RabbitMqClient.java) — broker client operations (*source Javadoc*).

## Cache and provider APIs

- BigQuery JDBC: [connection options](../../../providers/provider-bigquery/src/main/java/com/approok/provider/bigquery/BigQueryConnectionOptions.java), [pool](../../../providers/provider-bigquery/src/main/java/com/approok/provider/bigquery/BigQueryConnectionPool.java) and [SQL provider](../../../providers/provider-bigquery/src/main/java/com/approok/provider/bigquery/BigQueryProvider.java).

- [Cache registration](../../../approok-core/src/main/java/com/approok/cache/Caching.java) — create or retrieve a named cache (*source Javadoc*).
- [Scalar counts](../../../approok-core/docs/cache-aggregates.md) — predicates, routing and limits.
- [Snapshot API](../../../approok-core/docs/cache-snapshots.md#public-api) — publishing and querying an immutable view.
- [SQL transaction outcomes](../../../providers/docs/sql-transactions.md#deadlines-and-failure-outcomes) — deadlines and failures during a transaction.

## Gateway and Management HTTP APIs

- [Gateway OpenAPI endpoints](gateway-openapi.md) — methods, paths, response codes and route withdrawal.
- [Cluster and node API](../../../approok-app/docs/README.md#cluster-and-node-api) — topology and health responses from Management.
- [Cache](../../../approok-app/docs/README.md#cache-read-api), [queue](../../../approok-app/docs/README.md#queue-read-api) and [EventBus consumer](../../../approok-app/docs/README.md#eventbus-consumer-read-api) endpoints — workload observations.
- [TCP](../../../approok-app/docs/README.md#tcp-server-read-api) and [HTTP](../../../approok-app/docs/README.md#http-server-read-api) endpoints — server observations.
