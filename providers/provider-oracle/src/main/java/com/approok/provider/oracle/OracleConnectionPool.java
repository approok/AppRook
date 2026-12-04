package com.approok.provider.oracle;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import javax.sql.PooledConnection;
import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.provider.core.sql.SQLConnectionOptions;
import com.approok.provider.core.sql.SQLConnectionPool;
import oracle.jdbc.OracleConnection;
import oracle.jdbc.datasource.impl.OracleConnectionPoolDataSource;
import oracle.jdbc.datasource.impl.OracleDataSource;

/**
 * Owns and reuses physical Oracle JDBC connections. Return leased connections
 * to this pool when finished, then close the pool during application shutdown.
 */
public class OracleConnectionPool extends SQLConnectionPool {
    private OracleDataSource dataSource;
    private final Map<Connection, PooledConnection> physicalOwners = Collections.synchronizedMap(new IdentityHashMap<>());

    /**
     * Creates an unconfigured Oracle pool.
     *
     * @param context context used by asynchronous connection operations
     */
    public OracleConnectionPool(Context context) { super(context); }
    /**
     * Configures capacity and optional builder-driven pre-initialization.
     *
     * @param context hosting AppRook context
     * @param options options for this operation
     * @param size size for this operation
     * @param preInitialize whether pre initialize is enabled
     */
    public OracleConnectionPool(Context context, SQLConnectionOptions options, int size, boolean preInitialize) {
        super(context, options, size, preInitialize);
    }
    /**
     * Also configures legacy acquisition retry count and delay in milliseconds.
     *
     * @param context hosting AppRook context
     * @param options options for this operation
     * @param size size for this operation
     * @param preInitialize whether pre initialize is enabled
     * @param retries retries for this operation
     * @param delay delay before execution
     */
    public OracleConnectionPool(Context context, SQLConnectionOptions options, int size, boolean preInitialize, int retries, int delay) {
        super(context, options, size, preInitialize, retries, delay);
    }
    /** Borrows through common capacity accounting with autoCommit=true. */
    @Override public void getConnection(Handler<AsyncResult<Connection>> handler) { super.getConnection(handler); }
    /** Borrows through the same lifecycle with the requested auto-commit mode. */
    @Override public void getConnection(boolean autoCommit, Handler<AsyncResult<Connection>> handler) { super.getConnection(autoCommit, handler); }

    /** Creates a physical connection and retains its PooledConnection owner when applicable. */
    @Override public Connection createConnection() throws SQLException {
        OracleDataSource source = getDataSource();
        if (source instanceof OracleConnectionPoolDataSource pooledSource) {
            PooledConnection owner = pooledSource.getPooledConnection();
            try { Connection connection = owner.getConnection(); physicalOwners.put(connection, owner); return connection; }
            catch (SQLException error) { try { owner.close(); } catch (SQLException cleanup) { error.addSuppressed(cleanup); } throw error; }
        }
        return source.getConnection();
    }

    /** Lazily configures a single DataSource; network acquisition happens outside this monitor. */
    private synchronized OracleDataSource getDataSource() throws SQLException {
        if (dataSource == null) {
            OracleConnectionOptions options = getSqlConnectionOptions();
            OracleDataSource source = createDataSource(options.isUseOraclePooledConnection());
            source.setPassword(options.getPassword()); source.setUser(options.getUser());
            source.setConnectionProperties(options.getConfigurationProperties());
            if (options.getConnectionURL() != null) source.setURL(options.getConnectionURL());
            else {
                source.setDatabaseName(options.getDatabase()); source.setDataSourceName(options.getDataSourceName());
                source.setDescription(options.getDescription()); source.setDriverType(options.getDriverType());
                source.setImplicitCachingEnabled(options.isImplicitCachingEnabled());
                source.setExplicitCachingEnabled(options.isExclicitCachingEnabled()); source.setLoginTimeout(options.getLoginTimeout());
                source.setNetworkProtocol(options.getNetworkProtocol()); source.setPortNumber(options.getPort());
                source.setServerName(options.getHost()); source.setServiceName(options.getServiceName());
                source.setSingleShardTransactionSupport(options.isSingleShardTransactionSupport()); source.setTNSEntryName(options.getTnsEntry());
            }
            dataSource = source;
        }
        return dataSource;
    }

    /**
     * Creates the configured DataSource type; override for offline adapter lifecycle tests.
     *
     * @param pooled whether pooled is enabled
     * @return the resulting oracle data source
     * @throws SQLException the JDBC driver reports a database or connection error
     */
    protected OracleDataSource createDataSource(boolean pooled) throws SQLException {
        return pooled ? new OracleConnectionPoolDataSource() : new OracleDataSource();
    }

    /** Returns the checkout through common rollback, reset and stale-handle protection. */
    @Override public void releaseConnection(Connection connection) { super.releaseConnection(connection); }

    /** Closes both logical and physical pooled resources, preserving either close failure. */
    @Override protected void closePhysicalConnection(Connection connection) throws SQLException {
        PooledConnection owner = physicalOwners.remove(connection); SQLException failure = null;
        try { connection.close(); } catch (SQLException error) { failure = error; }
        if (owner != null) try { owner.close(); }
        catch (SQLException error) { if (failure == null) failure = error; else failure.addSuppressed(error); }
        if (failure != null) throw failure;
    }

    /** Uses the Oracle driver health probe on the physical connection. */
    @Override public boolean isUsable(Connection connection) {
        try { return connection.unwrap(OracleConnection.class).isUsable(); }
        catch (SQLException error) { return false; }
    }

    /** Returns Oracle-specific connection settings. */
    @Override public OracleConnectionOptions getSqlConnectionOptions() { return (OracleConnectionOptions) super.getSqlConnectionOptions(); }
}
