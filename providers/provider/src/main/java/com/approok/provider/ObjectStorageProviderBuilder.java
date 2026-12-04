package com.approok.provider;

import java.util.Objects;
import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.provider.core.objectstorage.ObjectStorageConnectionOptions;
import com.approok.provider.core.objectstorage.ObjectStorageProvider;
import com.approok.provider.core.sql.types.ConnectionType;
import com.approok.provider.s3.S3ObjectStorageProvider;

/** Builds an object storage provider through the optional S3 adapter. */
public final class ObjectStorageProviderBuilder implements DataSourceProviderBuilder<ObjectStorageProvider> {

    /** Creates a builder before the object storage settings have been set. */
    public ObjectStorageProviderBuilder() {
    }
    private Context context;
    private ConnectionType connectionType;
    private ObjectStorageConnectionOptions connectionOptions;

    @Override
    public void build(Handler<AsyncResult<ObjectStorageProvider>> handler) {
        Objects.requireNonNull(handler, "Object storage build handler is required");
        if (connectionType != ConnectionType.S3 || connectionOptions == null) {
            handler.handle(Future.failedFuture(new IllegalArgumentException("Select S3 and supply object storage settings")));
            return;
        }
        try {
            S3Support.open(connectionOptions, context, handler);
        } catch (NoClassDefFoundError error) {
            handler.handle(Future.failedFuture(new IllegalStateException(
                    "S3 requires the com.approok.provider:provider-s3 dependency", error)));
        }
    }

    /**
     * Sets the bucket and endpoint for the provider this builder creates.
     *
     * @param value the object storage connection options
     * @return this builder
     */
    public ObjectStorageProviderBuilder setConnectionOptions(ObjectStorageConnectionOptions value) {
        connectionOptions = value;
        return this;
    }

    @Override
    public ObjectStorageProviderBuilder setConnectionType(ConnectionType value) {
        connectionType = value;
        return this;
    }

    @Override
    public ConnectionType getConnectionType() { return connectionType; }

    @Override
    public ObjectStorageProviderBuilder setContext(Context value) {
        context = value;
        return this;
    }

    @Override
    public Context getContext() { return context; }

    /**
     * Loads the S3 implementation when the builder selects it.
     */
    private static final class S3Support {
        static void open(ObjectStorageConnectionOptions options, Context context,
                         Handler<AsyncResult<ObjectStorageProvider>> handler) {
            S3ObjectStorageProvider.open(options, context, handler);
        }
    }
}
