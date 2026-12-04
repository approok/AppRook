package com.approok.auth;

import java.io.IOException;
import java.net.URI;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

import com.approok.core.app.WiApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.app.WiLabsConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.web.app.RestAPIApplication;
import com.approok.web.config.HttpServerConfig;
import com.approok.web.http.route.HttpRouter;

import io.netty.util.concurrent.EventExecutor;

/** REST runtime that installs configured OAuth connection and OIDC login endpoints before listening. */
public final class OAuthConnectionsApplication extends RestAPIApplication {
    private static final long serialVersionUID = 1L;
    private final transient EventExecutor connectionWorker;
    /**
     * The discovery URI used to resolve Google's OpenID Connect endpoints.
     */
    private final URI googleDiscovery;
    private final transient GoogleCalendarClient.Endpoints googleCalendarFixture;
    private transient volatile OAuthCalendarConnections connections;
    private transient volatile GoogleOidcLogin oidcLogin;
    private transient CompletableFuture<Void> closing = CompletableFuture.completedFuture(null);
    private transient CompletableFuture<Void> initializationIdle = CompletableFuture.completedFuture(null);
    private transient CompletableFuture<AsyncResult<Void>> stopTask;
    private transient volatile boolean stopRequested;
    private transient int initializing;
    private transient Consumer<HttpRouter> browserRoutes;

    /**
     * Creates the runtime for a REST application with OAuth connections or OIDC login.
     *
     * @param name the name of the resource
     * @param config the configuration to apply
     */
    public OAuthConnectionsApplication(String name, AppRookConfig config) {
        this(name, AppRookConfig.toLegacy(config));
    }

    /**
     * Creates the application with legacy runtime settings.
     *
     * @param name application name
     * @param config runtime settings
     * @deprecated use {@link #OAuthConnectionsApplication(String, AppRookConfig)}
     */
    @Deprecated
    public OAuthConnectionsApplication(String name, WiLabsConfig config) {
        this(name, config, GoogleOidcProvider.GOOGLE_DISCOVERY, null);
    }

    // The package-private constructor lets integration tests use a local HTTPS provider.
    OAuthConnectionsApplication(String name, WiLabsConfig config, URI googleDiscovery) {
        this(name, config, googleDiscovery, null);
    }

    OAuthConnectionsApplication(String name, WiLabsConfig config, URI googleDiscovery, GoogleCalendarClient.Endpoints googleCalendarFixture) {
        super(name, config);
        connectionWorker = getWorkerEventLoopGroup().next();
        this.googleDiscovery = googleDiscovery;
        this.googleCalendarFixture = googleCalendarFixture;
    }

    /**
     * Supplies application browser routes before deployment, including for listener
     * reconfiguration.
     *
     * @param browserRoutes the advertised routes for browser clients
     */
    public void setBrowserRoutes(Consumer<HttpRouter> browserRoutes) {
        this.browserRoutes = Objects.requireNonNull(browserRoutes);
    }

    @Override
    protected boolean rejectPipelinedRequests() {
        return true;
    }

    @Override
    protected void prepareRoutes(Handler<AsyncResult<RouteConfiguration>> handler) {
        try {
            connectionWorker.execute(() -> {
                var prepared = stopRequested ? Future.<RouteConfiguration>failedFuture(initializationStopped())
                        : prepareConnections();
                try {
                    runOnContext(ignored -> {
                        synchronized (this) {
                            handler.handle(stopRequested ? Future.failedFuture(initializationStopped()) : prepared);
                        }
                    });
                } catch (RejectedExecutionException failure) {
                    handler.handle(Future.failedFuture(failure));
                }
            });
        } catch (RejectedExecutionException failure) {
            handler.handle(Future.failedFuture(failure));
        }
    }

    private AsyncResult<RouteConfiguration> prepareConnections() {
        try {
            JsonObject options = Objects.requireNonNull(appConfig(), "application config is required");
            if (options.containsKey("oidcLogin")) {
                var config = Objects.requireNonNull(options.getJsonObject("oidcLogin"), "application.oidcLogin must be an object");
                if (oidcLogin == null) oidcLogin = new GoogleOidcLogin(config, getEndPointConfig(), googleDiscovery);
            }
            var login = oidcLogin;
            if (options.containsKey("oauthConnections")) {
                var config = Objects.requireNonNull(options.getJsonObject("oauthConnections"),
                        "application.oauthConnections must be an object");
                boolean browserSession = Boolean.TRUE.equals(config.getBoolean("browserSession"));
                if (browserSession && login == null) throw new IllegalArgumentException("Calendar browserSession requires oidcLogin");
                if (connections == null) {
                    connections = new OAuthCalendarConnections(this, config, connectionWorker, browserSession ? login : null, googleCalendarFixture);
                }
            }
            var calendar = connections;
            if (calendar == null && login == null) throw new IllegalArgumentException("OAuth connections or OIDC login are required");
            if (calendar != null) calendar.validateEndpoint(getEndPointConfig());
            if (login != null) login.validateEndpoint(getEndPointConfig());
            return Future.succeededFuture(() -> {
                configureRoutes();
                if (calendar != null) calendar.register(this);
                if (login != null) login.register(this);
                if (browserRoutes != null) browserRoutes.accept(getRouter());
            });
        } catch (IOException | RuntimeException failure) {
            return Future.failedFuture(failure);
        }
    }

    @Override
    public void runConfiguration(JsonObject config, Handler<AsyncResult<Boolean>> handler) {
        var current = connections;
        var login = oidcLogin;
        if ((current != null || login != null) && config.containsKey("endPointConfiguration")) {
            try {
                var endpoint = Json.decodeValue(config.getJsonObject("endPointConfiguration").encode(), HttpServerConfig.class);
                if (current != null) current.validateEndpoint(endpoint);
                if (login != null) login.validateEndpoint(endpoint);
            } catch (RuntimeException failure) {
                handler.handle(Future.failedFuture(failure));
                return;
            }
        }
        super.runConfiguration(config, handler);
    }

    @Override
    public <T extends WiApplication> WiApplication initEndPoint(Handler<AsyncResult<T>> handler) {
        synchronized (this) {
            if (stopRequested) {
                handler.handle(Future.failedFuture(initializationStopped()));
                return this;
            }
            if (initializing++ == 0) initializationIdle = new CompletableFuture<>();
        }
        return super.<T>initEndPoint(result -> {
            if (result.succeeded()) {
                finishInitialization(stopRequested ? Future.failedFuture(initializationStopped()) : result, handler);
                return;
            }
            closeConnections().whenComplete((ignored, failure) -> {
                if (failure != null) result.cause().addSuppressed(failure);
                finishInitialization(result, handler);
            });
        });
    }

    private <T extends WiApplication> void finishInitialization(AsyncResult<T> result, Handler<AsyncResult<T>> handler) {
        CompletableFuture<Void> idle;
        synchronized (this) {
            idle = --initializing == 0 ? initializationIdle : null;
        }
        if (idle != null) idle.complete(null);
        handler.handle(result);
    }

    @Override
    public void stopApplication(Handler<AsyncResult<Void>> handler) {
        CompletableFuture<AsyncResult<Void>> task;
        CompletableFuture<Void> awaitInitialization = null;
        synchronized (this) {
            stopRequested = true;
            if (stopTask == null) {
                stopTask = new CompletableFuture<>();
                awaitInitialization = initializationIdle;
            }
            task = stopTask;
        }
        task.thenAccept(handler::handle);
        if (awaitInitialization != null) {
            awaitInitialization.thenRun(() -> super.stopApplication(stopped -> closeConnections()
                    .whenComplete((ignored, failure) -> completeStop(task, stopped, failure))));
        }
    }

    private void completeStop(CompletableFuture<AsyncResult<Void>> task, AsyncResult<Void> stopped, Throwable failure) {
        if (stopped.failed()) {
            if (failure != null) stopped.cause().addSuppressed(failure);
            synchronized (this) { stopTask = null; }
            task.complete(stopped);
        } else {
            task.complete(failure == null ? stopped : Future.failedFuture(failure));
        }
    }

    private static IllegalStateException initializationStopped() {
        return new IllegalStateException("OAuth connection endpoint stopped during initialization");
    }

    private synchronized CompletableFuture<Void> closeConnections() {
        if (oidcLogin != null) {
            oidcLogin.close();
            oidcLogin = null;
        }
        if (connections != null) {
            closing = connections.close();
            connections = null;
        }
        return closing;
    }
}
