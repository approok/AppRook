# Snowflake provider

The Snowflake adapter is planned for AppRook 0.2.1. Declare it explicitly alongside `com.approok.provider:provider` or an existing `com.approok:approok-all` dependency at the same AppRook version. Maven resolves Snowflake JDBC 4.4.1 through the adapter.

```xml
<dependency>
    <groupId>com.approok.provider</groupId>
    <artifactId>provider-snowflake</artifactId>
    <version>0.2.1</version>
</dependency>
```

The adapter uses the existing `sqlProvider()` builder.

The draft PR builds against the current AppRook 0.2.0 source reactor. To try the 0.2.1 coordinates before release, install from a separate source checkout with the AppRook parent and reactor aligned to 0.2.1, using the same local Maven repository for the build and the consumer. The release bump belongs to the shared reactor, including the parent of this adapter.

## Configuration

Copy [snowflake.json](examples/snowflake.json) and replace the account endpoint, user, role, warehouse, database and schema. The example uses key-pair authentication with a mounted PKCS#8 key file. For an encrypted key, populate `private_key_pwd` from your secret manager before building the options. [Snowflake authentication and driver parameters](https://docs.snowflake.com/en/developer-guide/jdbc/jdbc-parameters)

`properties` passes driver settings as strings. JSON booleans and numbers are converted to their text representation. Values set with `setUser` and `setPassword` take precedence over the corresponding property names, ignoring case. Supply passwords, OAuth tokens and key passphrases through application secrets. Keep connection secrets out of JDBC URLs and source-controlled examples. The driver also supports `jdbc:snowflake:auto?connectionName=analytics` and reads the named profile from `connections.toml`. The Snowflake driver defines precedence across its other settings. [Snowflake JDBC configuration](https://docs.snowflake.com/en/developer-guide/jdbc/jdbc-configure)

`poolSize` and `preInitialize` are AppRook settings. Prefill opens the requested JDBC sessions during builder initialization. Lazy initialization opens a session on the first SQL operation.

The example requests JSON results. If you select Arrow with JDBC 4.x on Java 16 or later, start the JVM with `--add-opens=java.base/java.nio=ALL-UNNAMED`. Supply Snowflake's optional JNA dependencies when using browser SSO or MFA token caching. [Snowflake JDBC runtime dependencies](https://docs.snowflake.com/en/developer-guide/jdbc/jdbc-configure#runtime-dependencies)

## Run a parameterized page

```java
var config = new JsonObject(Files.readString(Path.of("snowflake.json")));
var pool = new SnowflakeConnectionPool(context, SnowflakeConnectionOptions.fromJson(config),
        config.getInteger("poolSize"), config.getBoolean("preInitialize"));

DataSourceProviderBuilder.sqlProvider()
        .setContext(context)
        .setConnectionType(ConnectionType.Snowflake)
        .setSqlConnectionPool(pool)
        .build(opened -> {
            if (opened.failed()) {
                onFailure.handle(opened.cause());
                return;
            }
            String sql = "SELECT column1 AS ID FROM VALUES (3), (1), (2) WHERE column1 >= ? ORDER BY ID";
            opened.result().executeQuery(sql, 0, 1, QueryParameter.of(2), queried -> {
                if (queried.failed()) {
                    onFailure.handle(queried.cause());
                    return;
                }
                System.out.println(queried.result().toJsonArray());
            });
        });
```

`onFailure` is the application's `Handler<Throwable>`. Reuse the pool across operations and close it at application shutdown. Use a single SELECT with a deterministic `ORDER BY` at the same level as pagination. [Snowflake LIMIT and OFFSET](https://docs.snowflake.com/en/sql-reference/constructs/limit)

## Verify against a Snowflake account

The regular tests use the official JDBC driver with a local HTTP fixture. They cover builder initialization, login failure, bound query and pagination requests, lease reuse and session close. Live account verification is pending. Follow the [live verification runbook](live-verification.md) to check TLS, key-pair authentication and read-only queries against a dedicated Snowflake account.
