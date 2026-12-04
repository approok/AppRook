package com.approok.examples.support;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import com.approok.app.AbstractApplication;
import com.approok.app.ApplicationInitializer;
import com.approok.core.app.WiApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonObject;

/** Runs the AppRook JSON startup lifecycle for examples that own one local application. */
public final class ConfiguredStandalone extends AbstractApplication implements AutoCloseable {

    private final ApplicationInitializer initializer = new ApplicationInitializer(new String[0], this);
    private final CompletableFuture<WiApplication> ready = new CompletableFuture<>();

    /**
     * Prepares a standalone application using AppRook's configuration expansion rules.
     *
     * @param config application JSON with the runtime type and settings
     * @throws IOException if expansion cannot read a referenced file
     */
    public ConfiguredStandalone(JsonObject config) throws IOException {
        if (config.containsKey("clusterConfig")) {
            throw new IllegalArgumentException("This example expects a standalone application");
        }
        initializer.setConfig(config);
    }

    /**
     * Builds and deploys the configured application once.
     *
     * @return initialized AppRook runtime
     * @throws Exception if readiness cannot be confirmed
     */
    public WiApplication start() throws Exception {
        initializer.init();
        return ready.get(10, TimeUnit.SECONDS);
    }

    @Override
    public ApplicationInitializer getApplicationInitializer() {
        return initializer;
    }

    @Override
    public void built(WiApplication app) {
        ExampleSupport.prepareStandalone(app);
        super.built(app);
    }

    @Override
    public void deployed(WiApplication app) {
        ready.complete(app);
    }

    @Override
    public void onBuildException(Throwable cause) {
        ready.completeExceptionally(cause);
    }

    @Override
    public void stop(Handler<AsyncResult<Void>> handler) {
        Thread.startVirtualThread(() -> {
            AsyncResult<Void> result;
            try {
                close();
                result = Future.succeededFuture();
            } catch (Exception cause) {
                result = Future.failedFuture(cause);
            }
            handler.handle(result);
        });
    }

    @Override
    public void close() throws Exception {
        if (getApplication() != null) {
            ExampleSupport.shutdown(getApplication());
        }
    }
}
