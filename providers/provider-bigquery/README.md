# BigQuery provider

Add `com.approok.provider:provider-bigquery` alongside `com.approok.provider:provider` at version `0.1.0` from Maven Central. Applications that depend on `com.approok:approok-all:0.1.0` already receive the adapter. The adapter uses Google's JDBC driver through the existing AppRook `sqlProvider()` builder. [BigQuery provider on Maven Central](https://repo.maven.apache.org/maven2/com/approok/provider/provider-bigquery/0.1.0/)

The adapter bundles the Google JDBC driver and loads it on demand in a separate class loader. This keeps the driver’s Google HTTP libraries separate from Gmail and other application dependencies. The JVM needs a writable temporary directory for the bundled driver.

## Configuration

Copy [bigquery.json](examples/bigquery.json) and set `ProjectId`, `DefaultDataset`, and `Location` for your environment. `OAuthType` set to `3` uses Application Default Credentials from the application environment. [Google Cloud ADC](https://docs.cloud.google.com/docs/authentication/application-default-credentials)

`url` is the driver URL. `properties` accepts the driver's property names and string, number, or boolean values. Supply each option once across the two fields. Property names are case-insensitive. For example, `MaximumBytesBilled` limits the bytes billed per query and `UseQueryCache` controls BigQuery's result cache. Use the driver's documented string format for values such as `Labels` and `EndpointOverrides`. `poolSize` and `preInitialize` configure the AppRook pool. JDBC metadata returns the configured endpoint with credentials and query settings stripped. [Google JDBC connection properties](https://docs.cloud.google.com/bigquery/docs/jdbc-for-bigquery#connection_properties)

## Using the builder

```java
var config = new JsonObject(Files.readString(Path.of("bigquery.json")));
var options = BigQueryConnectionOptions.fromJson(config);
var pool = new BigQueryConnectionPool(context, options,
        config.getInteger("poolSize"), config.getBoolean("preInitialize"));

DataSourceProviderBuilder.sqlProvider()
        .setContext(context)
        .setConnectionType(ConnectionType.BigQuery)
        .setSqlConnectionPool(pool)
        .build(opened -> {
            if (opened.failed()) {
                onFailure.handle(opened.cause());
                return;
            }
            opened.result().executeQuery("SELECT ? AS message", QueryParameter.of("hello"), queried -> {
                if (queried.failed()) {
                    onFailure.handle(queried.cause());
                    return;
                }
                System.out.println(queried.result().toJsonArray().getFirst().getString("message"));
            });
        });
```

`onFailure` is the application's `Handler<Throwable>`. Reuse the pool for subsequent queries and close it during application shutdown. Prefill constructs JDBC connections and initializes credentials. The first query verifies service access. AppRook checks whether a pooled JDBC handle is closed before reuse. It skips the driver's `isValid()` query, which would otherwise submit an extra BigQuery job on every reuse.

Use a single GoogleSQL SELECT with a deterministic `ORDER BY` and supply the page size and offset through the existing `executeQuery` overload. Running statements in a JDBC transaction requires the driver's `EnableSession` option. BigQuery defines the statements supported within those transactions. [GoogleSQL transactions](https://docs.cloud.google.com/bigquery/docs/transactions)

For an `INT64` parameter, use `QueryParameter.create().addInt(7)` or `addLong(7L)`. Use `BigDecimal` with the decimal binding methods for BigQuery `NUMERIC` parameters.

For Arrow result paths such as the Storage Read API, open `java.nio` to Arrow as documented for the deployment's JVM. On the classpath, use `--add-opens=java.base/java.nio=ALL-UNNAMED`. [Apache Arrow JVM flags](https://arrow.apache.org/docs/17.0/java/install.html)

## Verification

`BigQueryProviderTest` runs the Google driver against a loopback Jobs API fixture to verify the configured properties, parameter binding, and ordered pagination. Use a Google Cloud project and ADC for an end-to-end service check.
