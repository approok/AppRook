package com.approok.provider;

import java.util.Objects;

import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.provider.core.keyvalue.KeyValueConnectionOptions;
import com.approok.provider.core.keyvalue.KeyValueProvider;
import com.approok.provider.core.sql.types.ConnectionType;
import com.approok.provider.redis.RedisKeyValueProvider;

/** Opens a configured Redis or Valkey connection through the optional Redis adapter. */
public class KeyValueProviderBuilder implements DataSourceProviderBuilder<KeyValueProvider> {

    /** Creates a builder before context and key-value connection settings have been supplied. */
    public KeyValueProviderBuilder() {
    }
    private Context context;
    private ConnectionType connectionType;
    private KeyValueConnectionOptions connectionOptions;

    @Override
    public void build(Handler<AsyncResult<KeyValueProvider>> handler) {
        Objects.requireNonNull(handler, "Key-value build handler is required");
        if (connectionType != ConnectionType.Redis && connectionType != ConnectionType.Valkey) {
            handler.handle(Future.failedFuture(new IllegalArgumentException("Select Redis or Valkey for the key-value builder")));
            return;
        }
        KeyValueConnectionOptions options = connectionOptions;
        if (options == null) {
            handler.handle(Future.failedFuture(new IllegalArgumentException("Key-value connection options are required")));
            return;
        }
        try {
            RedisSupport.open(options, context, handler);
        } catch (NoClassDefFoundError error) {
            handler.handle(Future.failedFuture(new IllegalStateException(
                    "Redis and Valkey require the com.approok.provider:provider-redis dependency", error)));
        }
    }

    /**
     * Supplies the connection settings to use instead of reading them from JSON.
     *
     * @param options the endpoint and connection settings
     * @return this builder
     */
    public KeyValueProviderBuilder setConnectionOptions(KeyValueConnectionOptions options) {
        connectionOptions = options;
        return this;
    }

    @Override
    public KeyValueProviderBuilder setConnectionType(ConnectionType type) {
        connectionType = type;
        return this;
    }

    @Override
    public ConnectionType getConnectionType() {
        return connectionType;
    }

    @Override
    public KeyValueProviderBuilder setContext(Context context) {
        this.context = context;
        return this;
    }

    @Override
    public Context getContext() {
        return context;
    }

    /**
     * Loads the Redis implementation when the builder selects it.
     */
    private static final class RedisSupport {
        static void open(KeyValueConnectionOptions options, Context context,
                         Handler<AsyncResult<KeyValueProvider>> handler) {
            RedisKeyValueProvider.open(options, context, handler);
        }
    }
}
