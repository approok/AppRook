package com.approok.provider.clickhouse;

import java.sql.SQLFeatureNotSupportedException;
import java.util.List;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.provider.core.sql.QueryParameter;
import com.approok.provider.core.sql.SQLOperationResult;
import com.approok.provider.core.sql.SQLTransaction;
import com.approok.provider.core.sql.TransactionOptions;
import com.approok.provider.core.sql.LimitOffsetSQLProvider;

/** ClickHouse adapter for the shared JDBC provider. */
public final class ClickHouseProvider extends LimitOffsetSQLProvider {
    @Override
    public void beginTransaction(TransactionOptions options, Handler<AsyncResult<SQLTransaction>> handler) {
        handler.handle(Future.failedFuture(new SQLFeatureNotSupportedException(
                "The ClickHouse JDBC provider supports auto-commit operations only")));
    }

    @Override
    public void executeBatchStatement(String statement, List<QueryParameter> values, int batchSize,
                                      String batchCallbackAddress, boolean continueOnError,
                                      Handler<AsyncResult<List<SQLOperationResult>>> handler) {
        handler.handle(Future.failedFuture(new SQLFeatureNotSupportedException(
                "The ClickHouse JDBC provider cannot honor the transactional batch contract")));
    }
}
