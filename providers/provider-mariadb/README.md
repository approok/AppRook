# MariaDB SQL provider

Add `com.approok.provider:provider-mariadb` at the same version as
`com.approok.provider:provider` to use MariaDB with `DataSourceProviderBuilder`.
The optional adapter brings MariaDB Connector/J and uses the shared SQL pool and
transaction API.

```java
var tls = new Properties();
tls.setProperty("sslMode", "verify-full");
tls.setProperty("serverSslCert", System.getenv("APPROOK_MARIADB_CA"));

var options = new MariaDbConnectionOptions()
        .setHost("db.example.com")
        .setPort(3306)
        .setDatabase("example")
        .setUser(System.getenv("APPROOK_MARIADB_USER"))
        .setPassword(System.getenv("APPROOK_MARIADB_PASSWORD"));
options.setConfigurationProperties(tls);

var pool = new MariaDbConnectionPool(context, options, 8, true);
DataSourceProviderBuilder.sqlProvider()
        .setContext(context)
        .setConnectionType(ConnectionType.MariaDB)
        .setSqlConnectionPool(pool)
        .build(onProviderReady);
```

Build the pool once and close it during application shutdown. Use
`setConnectionURL` for an explicit `jdbc:mariadb:` URL. Connector/J settings
such as connection deadlines and TLS trust can be passed in
`setConfigurationProperties`. With an explicit URL, use one source for
each driver setting and keep credentials in the options.

For offset/limit paging, provide an `ORDER BY` with a unique tie-breaker.
The supplied query must be valid as a parenthesized MariaDB query expression.

See [live integration tests](../docs/sql-integration-tests.md) for the shared
transaction contract, verified TLS fixture and commands.
