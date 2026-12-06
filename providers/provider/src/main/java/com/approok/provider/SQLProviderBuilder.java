package com.approok.provider;

import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.function.Function;
import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.provider.core.sql.JdbcUrlConnectionPool;
import com.approok.provider.core.sql.SQLConnectionPool;
import com.approok.provider.core.sql.SQLProvider;
import com.approok.provider.core.sql.TransactionOptions;
import com.approok.provider.core.sql.types.ConnectionType;
import com.approok.provider.core.sql.types.LetterCaseType;
import com.approok.provider.mariadb.MariaDbProvider;
import com.approok.provider.mssql.MsSQLProvider;
import com.approok.provider.mysql.MySQLProvider;
import com.approok.provider.oracle.OracleProvider;
import com.approok.provider.postgresql.PgSQLProvider;
import com.approok.provider.sqlite.SQLiteProvider;
import com.approok.provider.yugabytedb.YgSQLProvider;
import com.approok.security.Cipher;

/**
 * Assembles a JDBC provider around an application-owned pool. Match the pool to the
 * selected SQL dialect. URL preparation runs during build and optional prefill uses
 * the JDBC executor. Close the pool during application shutdown.
 */
public class SQLProviderBuilder implements DataSourceProviderBuilder<SQLProvider> {
    private Context context;
    private ConnectionType connectionType;
    private SQLConnectionPool sqlConnectionPool;
    private LetterCaseType defaultColumnLetterCase = LetterCaseType.ORIGINAL;
    private Cipher cipher;
    private Executor jdbcExecutor;
    private TransactionOptions transactionOptions = new TransactionOptions();

    /** Creates an empty builder; supply a connection type and matching pool before build. */
    public SQLProviderBuilder() { }
    /**
     * Connects the chosen dialect adapter to the configured pool and reports initialization.
     * The callback can run inline for configuration failures.
     * @param handler receives the configured provider or failure
     */
    @Override public void build(Handler<AsyncResult<SQLProvider>> handler) {
        SQLProvider provider;
        try {
            Objects.requireNonNull(sqlConnectionPool, "SQL connection pool is required");
            provider = switch (Objects.requireNonNull(connectionType, "SQL connection type is required")) {
                case MySQL -> new MySQLProvider();
                case PostgreSQL -> new PgSQLProvider();
                case YugaByteDB -> new YgSQLProvider();
                case MsSQL -> new MsSQLProvider();
                case Oracle -> new OracleProvider();
                case SQLite -> createSQLite();
                case MariaDB -> createMariaDb();
                case DuckDB -> createOptional("duckdb", pool -> DuckDbSupport.create(pool));
                case H2 -> createOptional("h2", pool -> H2Support.create(pool));
                case ClickHouse -> createOptional("clickhouse", pool -> ClickHouseSupport.create(pool));
                case CockroachDB -> createOptional("cockroachdb", pool -> CockroachDbSupport.create(pool));
                case BigQuery -> createOptional("bigquery", pool -> BigQuerySupport.create(pool));
                case Snowflake -> createOptional("snowflake", pool -> SnowflakeSupport.create(pool));
                default -> throw new IllegalArgumentException("Unsupported SQL adapter: " + connectionType);
            };
            provider.setContext(context); provider.setConnectionPool(sqlConnectionPool); provider.setCipher(cipher);
            provider.setDefaultColumnLetterCase(defaultColumnLetterCase); provider.setTransactionOptions(transactionOptions);
            if (jdbcExecutor != null) provider.setJdbcExecutor(jdbcExecutor);
            if (sqlConnectionPool instanceof JdbcUrlConnectionPool urlPool) urlPool.validateConfiguration();
            else sqlConnectionPool.getSqlConnectionOptions().buildURL();
        } catch (Throwable error) { deliver(handler, Future.failedFuture(error)); return; }
        try {
            provider.getJdbcExecutor().execute(() -> {
                AsyncResult<SQLProvider> result;
                try { if (sqlConnectionPool.isPreInitialize()) sqlConnectionPool.initConnections(); result = Future.succeededFuture(provider); }
                catch (Throwable error) { result = Future.failedFuture(error); }
                // Invoke application code outside the initialization try/catch.
                deliver(handler, result);
            });
        } catch (RuntimeException error) { deliver(handler, Future.failedFuture(error)); }
    }
    /** Selects the SQL dialect; the caller supplies its matching connection pool. */
    @Override public SQLProviderBuilder setConnectionType(ConnectionType value) { connectionType = value; return this; }
    /** Returns the selected SQL dialect. */
    @Override public ConnectionType getConnectionType() { return connectionType; }
    /** Attaches Context for provider services such as EventBus progress reporting. */
    @Override public SQLProviderBuilder setContext(Context value) { context = value; return this; }
    /** Returns the optional Context. */
    @Override public Context getContext() { return context; }
    /**
     * Returns the supplied connection pool.
     *
     * @return the SQL connection pool
     */
    public SQLConnectionPool getSqlConnectionPool() { return sqlConnectionPool; }
    /**
     * Supplies the application-owned connection pool.
     * @param value pool matching the selected adapter
     * @return this builder
     */
    public SQLProviderBuilder setSqlConnectionPool(SQLConnectionPool value) { sqlConnectionPool = value; return this; }
    /**
     * Returns the cipher, retaining the existing getter name for compatibility.
     *
     * @return the cipher
     */
    public Cipher withCipher() { return cipher; }
    /**
     * Configures encryption for subsequently built providers.
     *
     * @param value new cipher
     * @return this SQL provider builder
     */
    public SQLProviderBuilder withCipher(Cipher value) { cipher = value; return this; }
    /**
     * Returns default materialized column casing.
     *
     * @return the default column letter case
     */
    public LetterCaseType getDefaultColumnLetterCase() { return defaultColumnLetterCase; }
    /**
     * Configures default materialized column casing.
     *
     * @param value new default column letter case
     * @return this SQL provider builder
     */
    public SQLProviderBuilder withDefaultColumnLetterCase(LetterCaseType value) { defaultColumnLetterCase = value; return this; }
    /**
     * Supplies the executor used for JDBC work and pool prefill.
     * @param value application-owned executor for blocking driver work
     * @return this builder
     */
    public SQLProviderBuilder withJdbcExecutor(Executor value) { jdbcExecutor = Objects.requireNonNull(value); return this; }
    /**
     * Copies the transaction settings used by built providers.
     * @param value default options for new transactions
     * @return this builder
     */
    public SQLProviderBuilder withTransactionOptions(TransactionOptions value) { transactionOptions = new TransactionOptions(value); return this; }

    /** Reports a callback exception without emitting a second build result. */
    private static void deliver(Handler<AsyncResult<SQLProvider>> handler, AsyncResult<SQLProvider> result) {
        try { handler.handle(result); }
        catch (Throwable error) { System.getLogger(SQLProviderBuilder.class.getName()).log(System.Logger.Level.ERROR, "SQL provider build callback failed", error); }
    }

    private static SQLProvider createSQLite() {
        try {
            return SQLiteSupport.create();
        } catch (NoClassDefFoundError error) {
            throw new IllegalStateException("SQLite requires the com.approok.provider:provider-sqlite dependency", error);
        }
    }

    private static SQLProvider createMariaDb() {
        try {
            return MariaDbSupport.create();
        } catch (NoClassDefFoundError error) {
            throw new IllegalStateException("MariaDB requires the com.approok.provider:provider-mariadb dependency", error);
        }
    }

    private SQLProvider createOptional(String adapter, Function<SQLConnectionPool, SQLProvider> factory) {
        // The lambda invokes its adapter only after the optional-dependency handler is in place.
        try {
            return factory.apply(sqlConnectionPool);
        } catch (NoClassDefFoundError error) {
            throw new IllegalStateException("This connection type requires com.approok.provider:provider-" + adapter, error);
        }
    }

    private static void requirePool(SQLConnectionPool pool, Class<? extends SQLConnectionPool> type) {
        if (!type.isInstance(pool)) {
            throw new IllegalArgumentException("Supply a " + type.getSimpleName() + " for this connection type");
        }
    }

    private static final class DuckDbSupport {
        static SQLProvider create(SQLConnectionPool pool) {
            requirePool(pool, com.approok.provider.duckdb.DuckDbConnectionPool.class);
            return new com.approok.provider.duckdb.DuckDbProvider();
        }
    }

    private static final class H2Support {
        static SQLProvider create(SQLConnectionPool pool) {
            requirePool(pool, com.approok.provider.h2.H2ConnectionPool.class);
            return new com.approok.provider.h2.H2Provider();
        }
    }

    private static final class ClickHouseSupport {
        static SQLProvider create(SQLConnectionPool pool) {
            requirePool(pool, com.approok.provider.clickhouse.ClickHouseConnectionPool.class);
            return new com.approok.provider.clickhouse.ClickHouseProvider();
        }
    }

    private static final class CockroachDbSupport {
        static SQLProvider create(SQLConnectionPool pool) {
            requirePool(pool, com.approok.provider.cockroachdb.CockroachDbConnectionPool.class);
            return new com.approok.provider.cockroachdb.CockroachDbProvider();
        }
    }

    private static final class BigQuerySupport {
        static SQLProvider create(SQLConnectionPool pool) {
            requirePool(pool, com.approok.provider.bigquery.BigQueryConnectionPool.class);
            return new com.approok.provider.bigquery.BigQueryProvider();
        }
    }

    private static final class SnowflakeSupport {
        static SQLProvider create(SQLConnectionPool pool) {
            requirePool(pool, com.approok.provider.snowflake.SnowflakeConnectionPool.class);
            return new com.approok.provider.snowflake.SnowflakeProvider();
        }
    }

    /**
     * Creates the MariaDB SQL provider when the corresponding adapter is present.
     */
    private static final class MariaDbSupport {
        static SQLProvider create() {
            return new MariaDbProvider();
        }
    }

    // Keep the optional adapter out of the builder's verification path for other dialects.
    /**
     * Creates the SQLite SQL provider when the corresponding adapter is present.
     */
    private static final class SQLiteSupport {
        static SQLProvider create() {
            return new SQLiteProvider();
        }
    }
}
