# BigQuery provider

The instructions below apply to the AppRook 0.2.0 release candidate. Add `com.approok.provider:provider-bigquery` alongside `com.approok.provider:provider` at the same AppRook version. The `com.approok:approok-all` aggregate already includes the adapter. The adapter uses Google's JDBC driver through the AppRook `sqlProvider()` builder. For the published 0.1.0 setup, see the [0.1.0 BigQuery guide](https://github.com/approok/AppRook/blob/v0.1.0/providers/provider-bigquery/README.md).

## Install the JDBC driver

From the consuming project's directory, copy the Google BigQuery JDBC 1.10.0 all JAR from Maven Central.

```sh
mvn org.apache.maven.plugins:maven-dependency-plugin:3.11.0:copy "-Dartifact=com.google.cloud:google-cloud-bigquery-jdbc:1.10.0:jar:all" "-DoutputDirectory=target/jdbc"
```

Ship the copied JAR alongside your deployment, outside the application classpath. Pass its absolute path as a JVM option before the first BigQuery connection.

```text
-Dapprook.bigquery.jdbc.jar=/absolute/path/google-cloud-bigquery-jdbc-1.10.0-all.jar
```

For a launch script, put this option before `-jar` or the Java main class. Mount or copy the JAR to a readable path in each container or service instance that connects to BigQuery. The adapter opens it in a separate class loader so BigQuery and Gmail use their respective Google HTTP libraries.

## Migrate from 0.1.0

1. Update the AppRook modules together to 0.2.0. Version 0.1.0 carries its driver inside `provider-bigquery`.
2. Add the Maven copy step to your build or image and set the JVM property in your service launcher. Keep the JDBC URL, credentials, project and dataset settings from your current deployment.
3. Start a staging instance. Run a small BigQuery query using your existing credentials and, if the process also uses Gmail, verify a Gmail operation in the same instance. An invalid or missing driver path prevents the first BigQuery connection.
4. To roll back, restore the 0.1.0 AppRook dependencies and launcher. Version 0.1.0 obtains the driver from its own bundled JAR.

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

For the [live Java 21 check](../docs/cloud-integration-tests.md#local-bigquery), use a dedicated test project and a verified ADC file. The runner requires `APPROOK_IT_BIGQUERY_PROJECT`, `APPROOK_IT_BIGQUERY_LOCATION` and `GOOGLE_APPLICATION_CREDENTIALS`. It checks ordered pages over literal values and connection cleanup in both pool modes. Each query has a 10 MiB billing limit. The protected manual job uses short-lived federation.
