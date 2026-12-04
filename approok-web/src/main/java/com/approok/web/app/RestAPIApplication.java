package com.approok.web.app;

import java.util.Objects;
import java.util.UUID;
import com.approok.core.app.WiApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.app.WiLabsConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.async.Promise;
import com.approok.core.json.JsonObject;
import com.approok.web.http.HttpEndpoint;
import com.approok.web.http.HttpServer;
import com.approok.web.http.route.*;
import io.netty.handler.codec.http.HttpScheme;

/**
 * REST endpoint application that configures a server and registers its route catalog
 * for discovery. Add handlers through the router and observe live route mutations
 * when changing an already published catalog.
 */
public class RestAPIApplication extends AbstractWebApplication {
    private static final long serialVersionUID = 7924737880312204326L;
    /** Route instance. */
    private final String routeInstance = UUID.randomUUID().toString();
    /** Route revision. */
    private long routeRevision;
    /** Routes ready. */
    private boolean routesReady;
    /** Route publisher. */
    private HttpRoutePublisher routePublisher;
    /** Route listener. */
    private AutoCloseable routeListener;
    /** Catalog transport. */
    private com.approok.core.socket.spi.CommunicationSpi catalogTransport;
    /** Route catalog. */
    private volatile HttpRouteAdvertisement routeAdvertisement;
    /** Drain. */
    private DrainBatch drain;
    /** Applying mutations. */
    private boolean applyingMutations, stopping;
    private static final int MAX_PENDING_MUTATIONS = 1024;
    /** Route change waiting to apply and the completion promise returned to the caller. */
    private record Mutation(Runnable action, Promise<Void> completion) {}
    /** Groups route changes behind a common withdrawal operation and deadline. */
    private static final class DrainBatch {
        final java.util.List<Mutation> mutations = new java.util.ArrayList<>();
        final boolean shutdown;
        long revision;
        io.netty.util.concurrent.ScheduledFuture<?> timeout;
        DrainBatch(boolean shutdown) { this.shutdown = shutdown; }
    }

    /**
     * Creates a rest API application with the supplied name and runtime configuration.
     *
     * @param name name for this operation
     * @param config runtime configuration for this operation
     */
    public RestAPIApplication(String name, AppRookConfig config) {
        this(name, AppRookConfig.toLegacy(config));
    }

    /**
     * Creates the application with legacy runtime settings.
     *
     * @param name application name
     * @param wiLabsConfig runtime settings
     * @deprecated use {@link #RestAPIApplication(String, AppRookConfig)}
     */
    @Deprecated
    public RestAPIApplication(String name, WiLabsConfig wiLabsConfig) { super(name, wiLabsConfig); }

    @Override
    public <T extends WiApplication> WiApplication initEndPoint(Handler<AsyncResult<T>> handler) {
        boolean replace;
        synchronized (this) {
            replace = routesReady || drain != null;
            if (!replace) stopping = false;
        }
        if (replace) {
            webServer().stopGracefully().onComplete(stopped -> {
                if (stopped.failed()) handler.handle(Future.failedFuture(stopped.cause()));
                else initEndPoint(handler);
            });
            return this;
        }
        prepareRoutes(prepared -> {
            if (prepared.succeeded()) bindEndpoint(prepared.result(), handler);
            else handler.handle(Future.failedFuture(prepared.cause()));
        });
        return this;
    }

    private <T extends WiApplication> void bindEndpoint(RouteConfiguration routes, Handler<AsyncResult<T>> handler) {
        try {
            Objects.requireNonNull(getEndPointConfig(), "End Point Configuration must be set for the RestAPI Application");
            beforeHttpServerStop();
            // Refresh host/root/port metadata on configuration reload as well as first startup.
            if (getAttributes() == null) setAttributes(new java.util.HashMap<>());
            initAttributes(getAttributes());
            webServer = new HttpServer(this, getEndPointConfig(), rejectPipelinedRequests());
            HttpServer listeningServer = webServer();
            listeningServer.beforeStop(this::prepareRouteShutdown);
            listeningServer.onClose(ignored -> {
                synchronized (this) { if (webServer == listeningServer) beforeHttpServerStop(); }
            });
            if (routeListener != null) routeListener.close();
            router = new HttpRouter(this);
            routeListener = router.addRoutesChangedListener(this::refreshRouteCatalog);
            router.route().middleware().handler(router.getWebSecurity()::checkEndPointAccessPermission);
            routes.configure();
            if (cluster() != null && cluster().getCommunicationSpi() != null
                    && catalogTransport != cluster().getCommunicationSpi()) {
                if (routePublisher != null) routePublisher.close();
                catalogTransport = cluster().getCommunicationSpi();
                routePublisher = new HttpRoutePublisher(this);
            }
            refreshRouteCatalog();
            webServer().requestHandler(router).listen(result -> {
                if (result.succeeded()) {
                    synchronized (this) {
                        if (webServer != listeningServer || stopping || !listeningServer.isListening()) {
                            listeningServer.stop();
                            handler.handle(Future.failedFuture("HTTP endpoint replaced during initialization"));
                            return;
                        }
                        routesReady = true; refreshRouteCatalog();
                    }
                    handler.handle(Future.succeededFuture((T) this));
                } else {
                    beforeHttpServerStop();
                    handler.handle(Future.failedFuture(result.cause()));
                }
            });
        } catch (Exception failure) {
            beforeHttpServerStop();
            handler.handle(Future.failedFuture(failure));
        }
    }

    /**
     * Prepares the route configuration before creating or binding the HTTP listener.
     *
     * @param handler the callback to invoke for this operation
     */
    protected void prepareRoutes(Handler<AsyncResult<RouteConfiguration>> handler) {
        handler.handle(Future.succeededFuture(this::configureRoutes));
    }

    /** {@return whether the listener closes upon receiving overlapping HTTP/1.x requests} */
    protected boolean rejectPipelinedRequests() {
        return getEndPointConfig().getHttpSecurityConfig().getOauthResourceServer() != null;
    }

    /**
     * One route setup task that may need to read configuration or other resources.
     */
    @FunctionalInterface
    protected interface RouteConfiguration {
        /**
         * Registers the routes for this task.
         *
         * @throws java.io.IOException if the route configuration cannot be read
         */
        void configure() throws java.io.IOException;
    }

    /**
     * Registers routes on each newly created router before the HTTP listener starts.
     *
     * @throws java.io.IOException if route setup cannot read its required resources
     */
    protected void configureRoutes() throws java.io.IOException {
        if (getControllers() != null) getControllers().forEach(this::addRestController);
        if (getEndPointConfig().getHttpPaths() != null) initHttpPaths(router, getEndPointConfig().getHttpPaths());
    }

    /** Also called after programmatic route/controller additions, removals and replacements. */
    public synchronized void refreshRouteCatalog() {
        if (applyingMutations || drain != null && drain.revision != 0) return;
        if (router == null || getEndPointConfig() == null) return;
        JsonObject ep = getParsedEndPointConfig();
        HttpEndpoint endpoint = new HttpEndpoint(getEndPointConfig().isSsl() ? HttpScheme.HTTPS : HttpScheme.HTTP,
                ep == null ? getEndPointConfig().getHost() : ep.getString("host"), getEndPointConfig().getPort());
        var catalog = new HttpRouteCatalog(id(), routeInstance, ++routeRevision, routesReady,
                HttpRouteMatcher.path(getEndPointConfig().getRootPath()), endpoint, router.routeDescriptors());
        routeAdvertisement = new HttpRouteAdvertisement(catalog, routesReady ? router.gatewayOperations() : java.util.Map.of());
        if (drain == null) announceRoutesChanged();
    }

    /**
     * Router writes remain deferred while the old routes continue serving reserved requests.
     *
     * @param action action for this operation
     * @return future representing the operation outcome
     */
    public synchronized Future<Void> applyRouteMutation(Runnable action) {
        if (stopping) return Future.failedFuture("HTTP endpoint is stopping");
        if ((!routesReady && drain == null) || applyingMutations || routePublisher == null) {
            try { action.run(); return Future.succeededFuture(); }
            catch (RuntimeException failure) { return Future.failedFuture(failure); }
        }
        if (drain != null && drain.mutations.size() >= MAX_PENDING_MUTATIONS)
            return Future.failedFuture("HTTP route mutation queue is full");
        Promise<Void> completion = Promise.promise();
        boolean start = drain == null;
        if (start) drain = new DrainBatch(false);
        drain.mutations.add(new Mutation(action, completion));
        if (start) startDrain(drain);
        return completion.future();
    }

    synchronized boolean hasPendingRouteChange() { return drain != null; }

    private synchronized Future<Void> prepareRouteShutdown() {
        if (drain != null) return Future.failedFuture("HTTP route change is still draining; retry shutdown after its completion");
        if (!routesReady) return Future.succeededFuture();
        stopping = true;
        drain = new DrainBatch(true);
        Promise<Void> completion = Promise.promise();
        drain.mutations.add(new Mutation(() -> {}, completion));
        startDrain(drain);
        return completion.future();
    }

    private void startDrain(DrainBatch batch) {
        routesReady = false;
        refreshRouteCatalog();
        batch.revision = routeAdvertisement.catalog().revision();
        try {
            batch.timeout = getContextEventLoopGroup().next().schedule(() -> failDrain(batch,
                    new java.util.concurrent.TimeoutException("Gateway route withdrawal/drain was not acknowledged")),
                    getEndPointConfig().getRouteDrainTimeout(), java.util.concurrent.TimeUnit.MILLISECONDS);
            if (routePublisher == null) getContextEventLoopGroup().next().execute(() -> finishDrain(batch));
            else routePublisher.withdraw(routeAdvertisement, () -> finishDrain(batch));
        } catch (RuntimeException failure) { failDrain(batch, failure); }
    }

    private synchronized void finishDrain(DrainBatch batch) {
        if (drain != batch) return;
        Runnable commit = () -> {
            batch.timeout.cancel(false);
            applyingMutations = true;
            java.util.List<Throwable> failures = new java.util.ArrayList<>();
            for (Mutation mutation : batch.mutations) {
                try { mutation.action.run(); failures.add(null); }
                catch (RuntimeException failure) { failures.add(failure); }
            }
            applyingMutations = false;
            drain = null;
            routesReady = !batch.shutdown;
            refreshRouteCatalog();
            // Call application callbacks outside both the publisher and application locks.
            getContextEventLoopGroup().next().execute(() -> {
                for (int i = 0; i < batch.mutations.size(); i++) {
                    completeMutation(batch.mutations.get(i), failures.get(i));
                }
            });
        };
        if (routePublisher == null) commit.run();
        else routePublisher.commitWithdrawal(batch.revision, commit);
    }

    private synchronized void failDrain(DrainBatch batch, Throwable failure) {
        if (drain != batch) return;
        if (batch.timeout != null) batch.timeout.cancel(false);
        if (routePublisher != null) routePublisher.cancelWithdrawal(batch.revision);
        drain = null;
        stopping = false;
        routesReady = true;
        refreshRouteCatalog();
        logger().warn("HTTP route change retained existing routes: " + failure.getMessage());
        getContextEventLoopGroup().next().execute(() -> batch.mutations.forEach(m -> completeMutation(m, failure)));
    }

    private void completeMutation(Mutation mutation, Throwable failure) {
        try {
            if (failure == null) mutation.completion.tryComplete(); else mutation.completion.tryFail(failure);
        } catch (RuntimeException callbackFailure) { logger().error(callbackFailure); }
    }

    private void announceRoutesChanged() {
        if (routePublisher != null) routePublisher.changed(routeAdvertisement);
    }

    @Override protected void afterHttpServerStop() { closeRoutePublisher(); }

    synchronized void closeRoutePublisher() {
        if (routeListener != null) { try { routeListener.close(); } catch (Exception ignored) {} routeListener = null; }
        if (routePublisher != null) { routePublisher.close(); routePublisher = null; catalogTransport = null; }
    }

    @Override protected synchronized void beforeHttpServerStop() {
        if (router != null) router.closeOAuthResourceServer();
        if (drain != null) {
            DrainBatch abandoned = drain;
            if (abandoned.timeout != null) abandoned.timeout.cancel(false);
            if (routePublisher != null) routePublisher.cancelWithdrawal(abandoned.revision);
            drain = null;
            var failure = new IllegalStateException("HTTP listener closed before route drain completed");
            getContextEventLoopGroup().next().execute(() -> abandoned.mutations.forEach(m -> completeMutation(m, failure)));
        }
        routesReady = false;
        HttpRouteCatalog catalog = getRouteCatalog();
        if (catalog != null) {
            routeAdvertisement = new HttpRouteAdvertisement(new HttpRouteCatalog(id(), routeInstance, ++routeRevision,
                    false, catalog.rootPath(), catalog.endpoint(), catalog.routes()), java.util.Map.of());
            announceRoutesChanged();
        }
    }

    /** {@return the route catalog} */
    public HttpRouteCatalog getRouteCatalog() {
        var advertisement = routeAdvertisement;
        return advertisement == null ? null : advertisement.catalog();
    }

    HttpRouteAdvertisement routeAdvertisement() { return routeAdvertisement; }
    @Override public HttpServer webServer() { return (HttpServer) super.webServer(); }
}
