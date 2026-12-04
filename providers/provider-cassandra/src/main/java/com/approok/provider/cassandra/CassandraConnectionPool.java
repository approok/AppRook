package com.approok.provider.cassandra;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.provider.core.nosql.NoSQLConnectionPool;
import com.datastax.oss.driver.api.core.CqlSession;
import com.datastax.oss.driver.api.core.CqlSessionBuilder;
import com.datastax.oss.driver.api.core.config.DefaultDriverOption;
import com.datastax.oss.driver.api.core.config.DriverConfigLoader;

/** Owns one shared CQL session. The driver manages the physical connection pools. */
public final class CassandraConnectionPool extends NoSQLConnectionPool<CqlSession> implements AutoCloseable {
    private CompletableFuture<CqlSession> opening;
    private CompletableFuture<Void> closing;

    /** Creates an application-owned pool. Configure the options before building. */
    public CassandraConnectionPool(CassandraConnectionOptions options) {
        setConnectionOptions(Objects.requireNonNull(options));
    }

    @Override
    public CassandraConnectionOptions getConnectionOptions() {
        return (CassandraConnectionOptions) super.getConnectionOptions();
    }

    /** Opens the shared session once, without blocking the calling thread. */
    public synchronized CompletionStage<Void> initializeAsync() {
        if (closing != null) {
            return CompletableFuture.failedFuture(new IllegalStateException("Cassandra pool is closed"));
        }
        if (opening != null && !opening.isDone()) {
            return CompletableFuture.failedFuture(new IllegalStateException("Cassandra pool is already opening"));
        }
        if (opening == null || opening.isCompletedExceptionally()) {
            var attempt = new CompletableFuture<CqlSession>();
            opening = attempt;
            Thread.ofVirtual().name("approok-cassandra-connect").start(() -> {
                try {
                    attempt.complete(createConnection());
                } catch (Exception | LinkageError error) {
                    attempt.completeExceptionally(error);
                }
            });
        }
        return opening.thenAccept(session -> {
            synchronized (this) {
                if (closing != null) throw new IllegalStateException("Cassandra pool is closed");
            }
        });
    }

    @Override
    public void initConnections() {
        initializeAsync().toCompletableFuture().join();
    }

    @Override
    public void getConnection(Handler<AsyncResult<CqlSession>> handler) {
        CqlSession session;
        synchronized (this) {
            session = closing == null && opening != null && !opening.isCompletedExceptionally()
                    ? opening.getNow(null) : null;
        }
        handler.handle(session == null || session.isClosed()
                ? Future.failedFuture(new IllegalStateException("Cassandra pool is not open"))
                : Future.succeededFuture(session));
    }

    /** A shared session belongs to the pool and can be used by multiple callers. */
    @Override
    public void releaseConnection(CqlSession connection) {
    }

    /** Opens a standalone session. The recipient of this low-level method must close it. */
    @Override
    public CqlSession createConnection() {
        CassandraConnectionOptions options = getConnectionOptions();
        options.buildURL();
        var config = DriverConfigLoader.programmaticBuilder()
                .withDuration(DefaultDriverOption.CONNECTION_CONNECT_TIMEOUT, Duration.ofSeconds(5))
                .withDuration(DefaultDriverOption.CONNECTION_INIT_QUERY_TIMEOUT, Duration.ofSeconds(5));
        if (options.tls()) {
            config.withString(DefaultDriverOption.SSL_ENGINE_FACTORY_CLASS, "DefaultSslEngineFactory")
                    .withBoolean(DefaultDriverOption.SSL_HOSTNAME_VALIDATION, true);
        }
        CqlSessionBuilder builder = CqlSession.builder()
                .withConfigLoader(config.build())
                .withLocalDatacenter(options.localDataCenter())
                .addContactPoint(new InetSocketAddress(options.getHost(), options.getPort()));
        if (options.getDatabase() != null) builder.withKeyspace(options.getDatabase());
        if (options.getUser() != null) builder.withAuthCredentials(options.getUser(), options.getPassword());
        return builder.build();
    }

    /** Waits for any opening attempt and closes the driver-owned resources once. */
    public CompletionStage<Void> closeAsync() {
        CompletableFuture<CqlSession> attempt;
        CompletableFuture<Void> result;
        synchronized (this) {
            if (closing != null) return closing.copy();
            closing = result = new CompletableFuture<>();
            attempt = opening;
        }
        if (attempt == null) {
            result.complete(null);
        } else {
            attempt.handle((session, error) -> session)
                    .thenCompose(session -> session == null
                            ? CompletableFuture.completedFuture(null) : session.closeAsync())
                    .whenComplete((ignored, error) -> {
                        if (error == null) result.complete(null);
                        else result.completeExceptionally(error);
                    });
        }
        return result.copy();
    }

    /** Closes the pool from a blocking lifecycle thread. Use closeAsync in callbacks. */
    @Override
    public void close() {
        closeAsync().toCompletableFuture().join();
    }
}
