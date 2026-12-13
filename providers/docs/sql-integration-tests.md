# Live SQL transaction integration tests

The opt-in `provider-integration-tests` module runs one shared contract against real
MySQL, PostgreSQL, SQL Server, Oracle, YugabyteDB YSQL and MariaDB servers. It uses each
production provider, connection pool and vendor JDBC driver. Oracle runs the same
contract twice: direct `OracleDataSource` and `OracleConnectionPoolDataSource`.
There is no H2 replacement and no automatic skip when an engine is unavailable.

Run these commands from the AppRook repository root. The default regression command is Docker-free.

```powershell
pwsh -File providers/scripts/test-sql.ps1
```

Compile the integration sources and run the existing regression tests without
starting servers:

```powershell
pwsh -File providers/scripts/test-sql.ps1 -CompileIntegrationOnly
```

The Maven reactor builds the framework dependencies from this checkout. The
compile-only run checks the live test sources. Use `-Integration` to exercise
a database. Use `-Settings path/to/settings.xml` for custom Maven settings or
`-Offline` when the third-party dependencies are already cached.

## GitHub Actions

The [Live SQL providers workflow](../../.github/workflows/live-sql-providers.yml)
runs on pull requests to `main` and pushes to `main` that change SQL build or
test inputs. It also runs nightly at 00:17 UTC and supports manual dispatch.
Every job uses a disposable GitHub-hosted Ubuntu runner and runs on both JDK
21 and JDK 25 through the matrix.

| Engine | Fixture used by Actions | Coverage |
| --- | --- | --- |
| PostgreSQL and MySQL | Service containers in the same job | JDBC transaction, adapter and fixture unit tests, then both live transaction and builder suites. The MySQL connection requires encryption. |
| MariaDB | Dedicated container and temporary test CA | Live transaction and builder suites, including trusted-certificate and wrong-host cases. |
| Oracle Free | Testcontainers | Live transaction and builder suites with both direct and pooled Oracle data sources. |
| YugabyteDB YSQL | Testcontainers | Single-node live transaction and builder suites. |
| SQL Server Developer | Testcontainers on `main` after maintainer authorization | Live transaction suite. |

Before enabling the SQL Server matrix entries, a maintainer must review and
authorize the [Developer image terms](https://learn.microsoft.com/sql/linux/sql-server-linux-docker-container-deployment)
and set the repository Actions variable `LIVE_SQL_MSSQL_LICENSE_ACCEPTED` to
`true`. Pushes to `main`, nightly runs and manual runs on `main` can then start
the licensed fixture. Pull requests and runs without authorization report SQL
Server as untested in the job summary.

The workflow uses `-RequireAllIntegrationTests` to fail if a selected class has
no report, zero tests, skips or failures. Download the `live-sql-*` artifacts
for the tested commit SHA and per-class JUnit results. The SQL workflow runs
with disposable containers and fixture data on GitHub infrastructure. A
separately operated K3s run can use the external-mode runner and keep its own
results with its engine tag, JDK version and tested commit.

The live fixtures cover the shared transaction contract below. Multi-node
recovery, YugabyteDB discovery, Oracle and SQL Server certificate identity,
event-loop scheduling, provider dependency isolation and release endurance
need separate checks.

## What the shared contract checks

Each scenario creates two randomly named tables and committed seed data. A pool
with capacity one supplies the transaction; an independent native JDBC connection
checks the database outcome. DDL stays outside transaction scopes. MySQL and MariaDB tables
explicitly use InnoDB.

- Explicit transactions read a balance, compute a debit, update the account, read
  their pending write and insert a foreign-key ledger row using the returned
  value. Native session identifiers before and after the work must match.
- `withTransaction` chains asynchronous result-dependent reads, updates and
  chunked batch inserts. Its outer callback must see committed data and a returned
  pool lease.
- Pending writes remain hidden from another connection before commit. SQL Server
  may block the reader instead of returning an older version; only its native
  lock-timeout error is accepted in that case.
- Explicit rollback, repeated finalization, closing unfinished scopes, failed
  application Promises and rollback-only scopes leave the original balance intact.
- A native duplicate primary key rolls back earlier DML. An application cannot
  override a failed SQL step by completing the managed Promise successfully.
  SQLState and native error codes must survive exception wrapping.
- Failed batches roll back earlier successful chunks and preceding DML with chunk
  sizes `-1`, `1` and `2`. Successful batches with sizes `-1` and `2` stay pending
  until the owner finalizes. A short parameter row cannot inherit earlier bindings.
- A second session holds a real row lock. The transaction's one-second statement
  timeout must fail the blocked update, roll back its earlier write and allow a
  subsequent transaction to commit. The fixture releases its own lock after two
  seconds so drivers with delayed cancellation can still acknowledge rollback.
  An unrelated SQL error does not satisfy the timeout assertion. The core suite
  also checks that a driver returning success after the deadline cannot turn the
  failed step into a successful callback.
- Returning an unfinished raw pool lease rolls it back and restores auto-commit
  and isolation. A healthy physical session is reused through a new handle; a
  stale release cannot return the new borrow.
- The existing standalone batch API commits a successful `-1` batch, rolls back
  partial failed work and keeps failed-chunk summaries failed with
  `continueOnError`, while allowing later successful chunks to commit.

Each scenario checks pool accounting and reuse. Tables are dropped after the
scenario, including assertion failures, and fixture-owned containers are stopped.
Reports record each test-owned table creation and removal. Cleanup accepts only
the exact randomly named tables created by that fixture. Oracle uses `DROP TABLE
... PURGE` for those tables so their contents and indexes do not remain in its
recycle bin.
External schemas and servers remain caller-owned. Use a dedicated test schema
with create/drop table and DML privileges; external Oracle users also need a table
tablespace quota. Interrupted processes can leave `wlt_` tables behind. The tests
never enumerate or drop tables from earlier runs.

This suite exercises native server errors and statement cancellation. Lost commit
acknowledgements, network partitions, multi-node failover and distributed
transactions are outside this live contract; the existing core regression suite
continues to cover ambiguous outcomes with controlled JDBC faults.

## Disposable Docker servers

Use a JDK compatible with the resolved AppRook runtime artifacts (provider sources
target Java 21), Maven and a working Linux-container Docker endpoint supported
by [Testcontainers](https://java.testcontainers.org/supported_docker_environment/).
The fixture starts and stops one engine per test class. Initial image downloads and Oracle startup can take several
minutes; allow enough disk, memory and CI job time for database containers.

SQL Server's container requires operator acceptance of its image EULA. Review the
[SQL Server image terms](https://hub.docker.com/_/microsoft-mssql-server) and the
[Testcontainers license instructions](https://java.testcontainers.org/modules/databases/mssqlserver/)
before explicitly supplying the switch:

```powershell
# Default engines, including both Oracle connection modes:
pwsh -File providers/scripts/test-sql.ps1 -Integration -AcceptMssqlLicense

# One engine; no SQL Server image or license acceptance is involved:
pwsh -File providers/scripts/test-sql.ps1 -Integration -Database postgresql

# MariaDB is selected explicitly:
pwsh -File providers/scripts/test-sql.ps1 -Integration -Database mariadb

# A subset in PowerShell:
./providers/scripts/test-sql.ps1 -Integration -Database mysql,postgresql,yugabytedb
```

The SQL Server acceptance default is false. For a direct Maven invocation, pass
`-Dapprook.it.acceptMssqlLicense=true` to explicitly accept the license. No
license-acceptance resource file is committed. External mode does not launch a
SQL Server image or require acceptance. The Docker fixtures for MariaDB, MySQL
and PostgreSQL use the database name `approok_it`.
Images use explicit tags and can be overridden by environment variables:

| Engine | Default image | Override environment variable |
| --- | --- | --- |
| MariaDB | `mariadb:11.8.6-noble` | `APPROOK_IT_MARIADB_IMAGE` |
| MySQL | `mysql:8.4.0` | `APPROOK_IT_MYSQL_IMAGE` |
| PostgreSQL | `postgres:16.4` | `APPROOK_IT_POSTGRESQL_IMAGE` |
| SQL Server | `mcr.microsoft.com/mssql/server:2022-CU20-ubuntu-22.04` | `APPROOK_IT_MSSQL_IMAGE` |
| Oracle | `gvenzl/oracle-free:23.5-slim-faststart` | `APPROOK_IT_ORACLE_IMAGE` |
| YugabyteDB | `yugabytedb/yugabyte:2026.1.2.0-b137` | `APPROOK_IT_YUGABYTEDB_IMAGE` |

These are repeatable test baselines, not production version recommendations. Set
an override in the Maven process environment for that invocation. Native driver
versions come from the adapter dependencies; MySQL Connector/J is a test-scoped
dependency of the integration module.

Yugabyte uses its smart JDBC driver and the real `YgSQLConnectionPool`, with
load balancing disabled for this single-node contract. Discovered container
addresses are not generally routable from the host. This test configuration does
not verify cluster discovery or load balancing. The fixtures follow the
[Testcontainers database modules](https://java.testcontainers.org/modules/databases/)
and [YugabyteDB Docker startup](https://docs.yugabyte.com/stable/quick-start/docker/).

## Existing test servers

Set environment variables in the Maven process environment. Keep passwords out of
command-line arguments and JDBC URLs. Every selected engine requires its own URL,
user and password; a missing variable or wrong JDBC prefix fails the run.

| Engine | Required environment variables | JDBC URL shape |
| --- | --- | --- |
| MariaDB | `APPROOK_IT_MARIADB_URL`, `APPROOK_IT_MARIADB_USER`, `APPROOK_IT_MARIADB_PASSWORD` | `jdbc:mariadb://host:3306/test_database?sslMode=verify-full` |
| MySQL | `APPROOK_IT_MYSQL_URL`, `APPROOK_IT_MYSQL_USER`, `APPROOK_IT_MYSQL_PASSWORD` | `jdbc:mysql://host:3306/test_database` |
| PostgreSQL | `APPROOK_IT_POSTGRESQL_URL`, `APPROOK_IT_POSTGRESQL_USER`, `APPROOK_IT_POSTGRESQL_PASSWORD` | `jdbc:postgresql://host:5432/test_database` |
| SQL Server | `APPROOK_IT_MSSQL_URL`, `APPROOK_IT_MSSQL_USER`, `APPROOK_IT_MSSQL_PASSWORD` | `jdbc:sqlserver://host:1433;databaseName=test_database;encrypt=true` |
| Oracle | `APPROOK_IT_ORACLE_URL`, `APPROOK_IT_ORACLE_USER`, `APPROOK_IT_ORACLE_PASSWORD` | `jdbc:oracle:thin:@//host:1521/test_service` |
| YugabyteDB | `APPROOK_IT_YUGABYTEDB_URL`, `APPROOK_IT_YUGABYTEDB_USER`, `APPROOK_IT_YUGABYTEDB_PASSWORD` | `jdbc:yugabytedb://host:5433/test_database` |

Configure URL options such as TLS trust and MySQL public-key authentication to
match the supplied test environment. Passwords may be empty where the test server
allows it, but the password environment variable must exist. Do not reuse sample
application credentials from repository tests.

```powershell
# Once all five sets of test credentials are supplied:
pwsh -File providers/scripts/test-sql.ps1 -Integration -DatabaseMode external

# Once only PostgreSQL is ready:
pwsh -File providers/scripts/test-sql.ps1 -Integration -DatabaseMode external -Database postgresql
```

For MariaDB, use a dedicated, single-host test database. The Docker fixture
runs the transaction and builder cases against the disposable server. In
external mode, set `APPROOK_IT_MARIADB_TLS_CA` to the CA PEM path and include
`sslMode=verify-full` in the JDBC URL to run the certificate-verified connection
test. To run the host name rejection test as well, set
`APPROOK_IT_MARIADB_TLS_WRONG_HOST` to an alternate name for the same listener
that is absent from the certificate. The TLS cases are skipped when their
required settings are absent.

```powershell
pwsh -File providers/scripts/test-sql.ps1 -Integration -DatabaseMode external -Database mariadb
```

`-Database oracle` selects both Oracle connection modes. Selected classes are
passed to Maven Failsafe; a typo or zero matching tests fails rather than returning
success. Add `-RequireAllIntegrationTests` when every selected class and case
must execute. For MariaDB that mode also requires the two TLS settings above.
The script builds current workspace modules in the same Maven reactor so the
tests use the provider JARs built from the checkout.

## Direct Maven settings and compatibility

Use `-Dapprook.it.mode=external` to select an existing test server. The default
mode is `docker`. The `approok.it.core.version` Maven property overrides the
`provider-core` dependency version for the integration module and defaults to
that module's own version.

Existing `wilabs.it.*` properties and `WILABS_IT_*` environment variables are
accepted as aliases with the same suffix. The AppRook name takes precedence for
each setting, including a defined empty password and an explicit
`approok.it.acceptMssqlLicense=false`.

For image overrides the lookup order is `approok.it.<engine>.image` (lowercase
engine), `APPROOK_IT_<ENGINE>_IMAGE`, `wilabs.it.<engine>.image`,
`WILABS_IT_<ENGINE>_IMAGE`, then the default image. Blank image environment
variables are ignored.

## Reports and verification status

JUnit XML and text reports are written under
`provider-integration-tests/target/failsafe-reports`. Reports include server and
driver versions, test class, scenario and batch chunk size. Existing regression
results remain under each module's `target/surefire-reports`.

On 2026-10-24, an external run against the supplied **test environments** completed
76 integration tests with zero failures, errors or skips:

| Engine | Observed server version | Connection mode | Passed |
| --- | --- | --- | --- |
| SQL Server | `15.00.2180` | Native JDBC pool | 19 |
| Oracle | `19.3.0.0.0` | Direct OracleDataSource | 19 |
| Oracle | `19.3.0.0.0` | OracleConnectionPoolDataSource | 19 |
| YugabyteDB YSQL | `15.12-YB-2025.1.0.1-b0` | Smart JDBC driver, discovery disabled | 19 |

The same run passed 58 regression tests; one existing disabled sample test stayed
skipped. Strict Javadoc checks passed. Java 25.0.2 was used because the runtime JAR
used in that run contains Java 25 class files, although provider
sources target Java 21.

To rerun this subset after supplying its environment variables, use PowerShell:

```powershell
./providers/scripts/test-sql.ps1 -Integration -DatabaseMode external -Database yugabytedb,mssql,oracle
```

Only attachment entries explicitly labelled as test were selected. Neither
production endpoint was contacted. Test DML addressed only the fixture-owned
randomly named tables; existing application tables and rows were not used.
Credentials were supplied only through the child-process environment and were not
written into repository files, generated reports or execution logs.

The final run created and removed all 152 test tables. The preceding diagnostic
run also removed all of its 76 test tables, including failed scenarios. Before
and after catalog inventories matched for every selected test database: no
existing table disappeared and no added table remained. Oracle's object inventory
also matched, with zero test-owned entries remaining in its recycle bin.

The external run exposed a driver completing a statement successfully after the
provider deadline. SQLTransaction now reports that late reply as a failed step
and preserves rollback. A dedicated regression test first reproduced the issue
and passed after the fix. The raw-lease test also sets isolation before its first
SQL, as PostgreSQL-compatible drivers require. The lock-timeout test releases its
own blocker after the deadline so delayed native cancellation does not prevent
the test from observing an acknowledged rollback. Unresponsive cancellation can
still produce the documented UNKNOWN outcome; it is not reclassified as rollback.

The October run covered only the four suites listed above. Use those classes'
XML reports and `failsafe-summary.xml` for its results. The MySQL and PostgreSQL
suites have their own GitHub Actions reports.
