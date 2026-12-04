# SQLite provider

Use SQLite for a file-backed database embedded in the application process. Each pool uses one local file. Configure the path before opening the pool and close the pool when the application stops.

## Maven

Add `com.approok.provider:provider-sqlite:0.1.0` to opt in to SQLite and its JDBC driver. Add `com.approok.provider:provider:0.1.0` when using `DataSourceProviderBuilder`.

## Java

Set the file path with `SQLiteConnectionOptions#setDatabase`, pass the options to `SQLiteConnectionPool`, and select `ConnectionType.SQLite` on `DataSourceProviderBuilder.sqlProvider()`. The normal `SQLProvider` query and transaction methods are available. For an application that depends on the SQLite adapter alone, create a `SQLiteProvider` and attach the pool with `setConnectionPool`.

[SQLiteExample](../provider/src/test/java/provider/test/SQLiteExample.java) takes a database file path as its only argument, inserts a note in a managed transaction, and prints the stored count. Use a path in an existing writable directory, such as `./sqlite-example.db`. Running it again adds a note to the same database.

For a classpath launch on Java 25, pass `--enable-native-access=ALL-UNNAMED` so Xerial can load SQLite’s native library without a warning.

SQLite allows one writer at a time. `setBusyTimeoutMillis` sets the lock wait for each opened connection, with a default of 5,000 ms. SQLite reports lock contention through the existing failure callback. Foreign keys are enabled by default. Driver properties can be supplied through `setConfigurationProperties`, and the typed busy timeout takes precedence over the `busy_timeout` property.

Run the file-backed tests and sample smoke test from the repository root.

```sh
mvn -pl :provider -am test -Dtest=SQLiteProviderTest -Dsurefire.failIfNoSpecifiedTests=false
```
