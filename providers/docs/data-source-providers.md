# Data source providers

## Scope and order

The plan covers the data sources in the December 2026 DataGrip screenshot and includes Amazon DynamoDB, Databricks SQL, and Denodo from the current JetBrains catalog. JetBrains uses its support tiers to describe IDE features such as introspection and completion. AppRook uses database operations exercised through the public builder to establish support. [DataGrip data sources](https://www.jetbrains.com/help/datagrip/managing-data-sources.html)

Before this expansion, AppRook had twelve database and search backends. The SQL adapters were PostgreSQL, MySQL, SQL Server, Oracle, YugabyteDB, MariaDB, and SQLite. The other backends were MongoDB, Couchbase, Redis, Valkey, and Elasticsearch. Redis and Valkey share one adapter. The Filesystem and S3 providers cover file and object storage.

The [Stack Overflow Developer Survey 2026 database question](https://survey.stackoverflow.co/2026/technology/data/databases) covers 12,061 respondents. Among relevant additions, the reported past-year usage was DynamoDB 9.3%, BigQuery 6.7%, DuckDB 5.7%, H2 4.7%, Snowflake 4.5%, Databricks SQL 4.2%, ClickHouse 3.6%, Cassandra 2.5%, IBM Db2 2.2%, Redshift 2.2%, and CockroachDB 1.0%. These are shares of survey respondents. DB-Engines provides a separate interest signal based on sources such as searches, technical discussions, and job postings. Where the survey has no dedicated entry, the order uses the AppRook use case, driver availability, and cost of obtaining a reproducible test environment. [DB-Engines ranking methodology](https://db-engines.com/en/ranking_definition)

| Package | Data sources in delivery order | First release acceptance |
| --- | --- | --- |
| 1 | DuckDB, H2, ClickHouse, Cassandra, CockroachDB | On-disk and in-memory JDBC for DuckDB and H2, ClickHouse parameterized writes and ordered pages, native Cassandra bind and paging, CockroachDB commit and rollback |
| 2 | BigQuery, Snowflake, DynamoDB, Redshift, Databricks SQL | Parameter and result type round trips with cloud authentication in an authorized sandbox. For DynamoDB, verify conditional writes and continuation keys on DynamoDB Local and an AWS test table. [BigQuery JDBC](https://docs.cloud.google.com/bigquery/docs/jdbc-for-bigquery), [Snowflake JDBC](https://docs.snowflake.com/en/developer-guide/jdbc/jdbc-using), [DynamoDB Local](https://docs.aws.amazon.com/amazondynamodb/latest/developerguide/DynamoDBLocal.html), [Redshift JDBC](https://docs.aws.amazon.com/redshift/latest/mgmt/jdbc20-download-driver.html), [Databricks JDBC](https://docs.databricks.com/aws/en/integrations/jdbc-oss/authentication) |
| 3 | Azure SQL Database, Azure Synapse Analytics, Amazon DocumentDB, Amazon Athena, Google Cloud Spanner | Exercise each service's authentication, TLS, and supported transaction or query behavior. Start Azure SQL and Synapse from SQL Server JDBC and DocumentDB from the MongoDB driver. Add a distinct adapter if the behavior requires it. [Microsoft JDBC compatibility](https://learn.microsoft.com/en-us/sql/connect/jdbc/microsoft-jdbc-driver-for-sql-server-support-matrix), [DocumentDB programmatic connections](https://docs.aws.amazon.com/documentdb/latest/developerguide/connect_programmatically.html) |
| 4 | Trino, Presto, Apache Spark, Apache Hive, TiDB | Validate catalog and schema selection plus representative result types against real engines. Validate TiDB transaction and retry behavior through the MySQL wire protocol. |
| 5 | IBM Db2 LUW, Firebird, HSQLDB, Greenplum, Microsoft SQL Server LocalDB | Validate a parameterized query and commit/rollback for each dialect. Use a Windows fixture for LocalDB before documenting it under the SQL Server adapter. |
| 6 | SingleStore, Vertica, Apache Ignite, Apache Phoenix, Apache Derby | Write and query on the active engines. Derby is a legacy compatibility candidate since Apache has retired it. It needs a specific user scenario before implementation. [Apache Derby status](https://db.apache.org/derby/) |
| 7 | SAP HANA, Teradata Vantage, Exasol, Sybase ASE, IBM Informix | Obtain an authorized server and verify JDBC driver distribution, connection authentication, and representative parameter and result types for each. |
| 8 | InterSystems IRIS, OpenEdge, Mimer SQL, Tibero, Tarantool | Validate vendor-specific driver distribution and representative production operations. Use a native tuple/space workflow for Tarantool. |
| 9 | Denodo | Verify parameterized reads and catalog discovery against an authorized Virtual DataPort instance. |

The first package prioritizes engines that can be verified locally or in K3s. The second starts with hosted analytics and DynamoDB. Managed service variants can share a module, so the number of data source names in the plan differs from the number of Maven artifacts.

## Package 1 usage

Add com.approok.provider:provider and the corresponding optional adapter to the application's Maven dependencies. Use the same AppRook version for both. Each adapter can also be used directly with the provider-core SPI.

| Data source | Optional artifact | Options and pool | Example URL |
| --- | --- | --- | --- |
| DuckDB | `provider-duckdb` | `DuckDbConnectionOptions`, `DuckDbConnectionPool` | `jdbc:duckdb:/data/events.duckdb` or `jdbc:duckdb:memory:events` |
| H2 | `provider-h2` | `H2ConnectionOptions`, `H2ConnectionPool` | `jdbc:h2:./data/events` or `jdbc:h2:mem:events` |
| ClickHouse | `provider-clickhouse` | `ClickHouseConnectionOptions`, `ClickHouseConnectionPool` | `jdbc:clickhouse:https://clickhouse.example.com:8443/default` |
| CockroachDB | `provider-cockroachdb` | `CockroachDbConnectionOptions`, `CockroachDbConnectionPool` | `jdbc:postgresql://cockroach.example.com:26257/app?sslmode=verify-full` |
| Cassandra | `provider-cassandra` | `CassandraConnectionOptions`, `CassandraConnectionPool` | Set the native port, contact point and local data center in the options |

```java
var options = new DuckDbConnectionOptions("jdbc:duckdb:memory:events");
var pool = new DuckDbConnectionPool(context, options, 2, true);

DataSourceProviderBuilder.sqlProvider()
        .setContext(context)
        .setConnectionType(ConnectionType.DuckDB)
        .setSqlConnectionPool(pool)
        .build(result -> {
            if (result.succeeded()) {
                SQLProvider provider = result.result();
                // Use the existing query, statement, and transaction methods.
            }
        });
```

Close the application-owned pool during shutdown. An unnamed in-memory database, such as a bare `jdbc:duckdb:` or `jdbc:h2:mem:`, requires a pool size of one. When that physical connection closes, the database contents are lost. Name the database to share it across physical connections. DuckDB file databases use the native JDBC runtime and writers normally share the same process. For paginated JDBC queries, pass one SELECT with a deterministic ORDER BY and no existing LIMIT or OFFSET. [DuckDB JDBC connections](https://duckdb.org/docs/current/clients/java/connecting), [H2 connection modes](https://h2database.github.io/html/features.html)

ClickHouse supports auto-commit statements, including inserts, and paginated queries. The transaction callback reports an unsupported operation before transaction work begins. Configure HTTPS and certificate verification for authenticated remote connections. CockroachDB uses the PostgreSQL driver. If CockroachDB returns SQLSTATE 40001, the application can decide whether to retry the whole transaction. [ClickHouse Java JDBC](https://clickhouse.com/docs/integrations/language-clients/java/jdbc), [CockroachDB transaction retry errors](https://www.cockroachlabs.com/docs/stable/transaction-retry-error-reference)

```java
var options = new CassandraConnectionOptions("cassandra.example.com", 9042, "datacenter1").withTls();
var pool = new CassandraConnectionPool(options);

DataSourceProviderBuilder.noSqlProvider()
        .setContext(context)
        .setConnectionType(ConnectionType.Cassandra)
        .setNoSQLConnectionPool(pool)
        .build(result -> {
            if (result.succeeded()) {
                var cassandra = (CassandraProvider) result.result();
                cassandra.getConnection(open -> {
                    if (open.succeeded()) {
                        CqlSession session = open.result();
                        // Use prepareAsync and executeAsync with this shared session.
                    }
                });
            }
        });
```

The Cassandra builder opens one driver session. Use the driver's CQL paging and consistency options. The application owns the pool and can call `pool.closeAsync()` to close it without blocking a lifecycle callback. With TLS enabled, the driver uses trust configured for the application JVM and verifies the host. [Apache Cassandra Java driver](https://apache.github.io/cassandra-java-driver/4.19.0/)

## Repeat the verification

Run the embedded tests from the repository root.

```powershell
mvn -pl providers/provider -am "-Dtest=EmbeddedDataSourceTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

For the server suite, point the environment at dedicated disposable databases. The tests create and drop their own uniquely named objects. Variables used by the suite are `APPROOK_IT_CLICKHOUSE_URL`, `APPROOK_IT_CLICKHOUSE_USER`, `APPROOK_IT_CLICKHOUSE_PASSWORD`, `APPROOK_IT_CASSANDRA_HOST`, `APPROOK_IT_CASSANDRA_PORT`, `APPROOK_IT_CASSANDRA_DC`, `APPROOK_IT_COCKROACH_URL`, and `APPROOK_IT_COCKROACH_USER`.

```powershell
mvn -pl providers/provider -am "-Dtest=DataSourcePacketK3sIT" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

### Test one server

The [live data source workflow](../../.github/workflows/live-data-sources.yml) runs on GitHub-hosted machines for relevant pull requests to main and pushes to main, every day at 01:17 UTC and on manual dispatch. Each job starts one disposable container with a port published on loopback. No cluster credentials or local runners are required.

| Server | Java | Required cases per job | Checks |
| --- | --- | ---: | --- |
| Cassandra 5.0.9 | 21, 25 | 2 | Shared session, native CQL pages, update and deletion, repeated close and unreachable contact point |
| ClickHouse 26.8.63.7 | 21, 25 | 1 | Parameterized inserts, ordered pages, synchronous mutations, authentication failure, unsupported transactions and returned connections |
| CockroachDB v26.2.14 | 21, 25 | 1 | Commit, rollback, parameterized update and deletion, and both connections returned to the pool |

CockroachDB runs only on main after a maintainer confirms existing authorization for the [CockroachDB Software License](https://www.cockroachlabs.com/cockroachdb-software-license/) and sets the repository variable `LIVE_COCKROACHDB_26_2_14_APPROVED` to `true`. Pull requests and unauthorized runs report that CockroachDB did not run. The workflow neither requests a license key nor creates an account.

Use these fixtures only with synthetic data in an isolated environment. The ClickHouse job generates a temporary password. The Cassandra and CockroachDB jobs use unauthenticated single nodes on the disposable runner. The jobs do not test TLS, replication or failover. The standard Maven build checks that the optional adapters stay off the base consumer's classpath.

To run a single suite, forward the server to loopback and set just its environment variables from the list above. For ClickHouse use a JDBC URL such as `jdbc:clickhouse://127.0.0.1:8123/default` and supply the password through the process environment. Use the configured local data center for Cassandra. For CockroachDB use a dedicated authorized node with a PostgreSQL JDBC URL. Run the matching command from the repository root with PowerShell 7.

```powershell
pwsh -NoProfile -File providers/scripts/test-data-source.ps1 -Server cassandra
pwsh -NoProfile -File providers/scripts/test-data-source.ps1 -Server clickhouse
pwsh -NoProfile -File providers/scripts/test-data-source.ps1 -Server cockroachdb
```

The runner removes the previous XML report and requires the exact test methods for the selected server. A missing report, an unexpected case, a skip or a failed test fails the job. Inspect `providers/provider/target/surefire-reports/TEST-com.approok.provider.DataSourcePacketK3sIT.xml` locally. Hosted jobs upload the report and `tested-revision.txt` in `live-<server>-java-<version>`.
