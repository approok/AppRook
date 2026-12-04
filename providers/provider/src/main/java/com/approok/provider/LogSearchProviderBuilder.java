package com.approok.provider;

import java.util.Objects;

import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.provider.core.logsearch.LogSearchConnectionOptions;
import com.approok.provider.core.logsearch.LogSearchProvider;
import com.approok.provider.core.sql.types.ConnectionType;
import com.approok.provider.elasticsearch.ElasticsearchLogSearchProvider;

/** Builds a log search provider through the optional Elasticsearch adapter. */
public final class LogSearchProviderBuilder implements DataSourceProviderBuilder<LogSearchProvider> {

    /** Creates a builder before the log search endpoint and index have been set. */
    public LogSearchProviderBuilder() {
    }
    private Context context;
    private ConnectionType connectionType;
    private LogSearchConnectionOptions options;

    @Override
    public void build(Handler<AsyncResult<LogSearchProvider>> handler) {
        Objects.requireNonNull(handler, "Log search build handler is required");
        if (connectionType != ConnectionType.Elasticsearch || options == null) {
            handler.handle(Future.failedFuture(new IllegalArgumentException("Select Elasticsearch and supply log search settings")));
            return;
        }
        try {
            ElasticsearchSupport.open(options, context, handler);
        } catch (NoClassDefFoundError error) {
            handler.handle(Future.failedFuture(new IllegalStateException(
                    "Elasticsearch requires the com.approok.provider:provider-elasticsearch dependency", error)));
        }
    }

    /**
     * Sets the endpoint and index for the provider this builder creates.
     *
     * @param value the log search connection options
     * @return this builder
     */
    public LogSearchProviderBuilder setConnectionOptions(LogSearchConnectionOptions value) {
        options = value;
        return this;
    }

    @Override
    public LogSearchProviderBuilder setConnectionType(ConnectionType value) {
        connectionType = value;
        return this;
    }

    @Override
    public ConnectionType getConnectionType() { return connectionType; }

    @Override
    public LogSearchProviderBuilder setContext(Context value) {
        context = value;
        return this;
    }

    @Override
    public Context getContext() { return context; }

    /**
     * Loads the Elasticsearch implementation when the builder selects it.
     */
    private static final class ElasticsearchSupport {
        static void open(LogSearchConnectionOptions options, Context context,
                         Handler<AsyncResult<LogSearchProvider>> handler) {
            ElasticsearchLogSearchProvider.open(options, context, handler);
        }
    }
}
