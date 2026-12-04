package com.approok.provider.cassandra;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.provider.core.nosql.NoSQLProvider;
import com.datastax.oss.driver.api.core.CqlSession;

/** Supplies the shared CQL session to applications using the native Cassandra driver. */
public final class CassandraProvider extends NoSQLProvider<CqlSession> {
    @Override
    public void getConnection(Handler<AsyncResult<CqlSession>> handler) {
        getConnectionPool().getConnection(handler);
    }

    @Override
    public void releaseConnection(CqlSession connection) {
        getConnectionPool().releaseConnection(connection);
    }

    @Override
    public CassandraConnectionPool getConnectionPool() {
        return (CassandraConnectionPool) super.getConnectionPool();
    }
}
