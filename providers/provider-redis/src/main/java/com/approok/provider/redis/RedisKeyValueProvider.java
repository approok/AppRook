package com.approok.provider.redis;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.telemetry.TraceContext;
import com.approok.provider.core.keyvalue.KeyValueConnectionOptions;
import com.approok.provider.core.keyvalue.KeyValueProvider;
import io.lettuce.core.ClientOptions;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.SetArgs;
import io.lettuce.core.SocketOptions;
import io.lettuce.core.SslVerifyMode;
import io.lettuce.core.TimeoutOptions;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.async.RedisAsyncCommands;
import io.lettuce.core.codec.StringCodec;
import io.lettuce.core.protocol.ProtocolVersion;

/** One owned, asynchronous RESP connection to a Redis or Valkey server. */
public final class RedisKeyValueProvider implements KeyValueProvider {
    private static final int MAX_PENDING_OPERATIONS = 256;

    private final RedisClient client;
    private final StatefulRedisConnection<String, String> connection;
    private final long shutdownTimeoutMillis;
    private final Semaphore pendingReplies = new Semaphore(MAX_PENDING_OPERATIONS);
    private volatile Context context;
    private volatile CompletionStage<Void> closing;

    private RedisKeyValueProvider(RedisClient client, StatefulRedisConnection<String, String> connection,
                                  Context context, long shutdownTimeoutMillis) {
        this.client = client;
        this.connection = connection;
        this.context = context;
        this.shutdownTimeoutMillis = shutdownTimeoutMillis;
    }

    /**
     * Opens and authenticates the connection before reporting the provider.
     *
     * @param options the connection options for the provider
     * @param context the AppRook runtime context
     * @param handler the callback to invoke for this operation
     */
    public static void open(KeyValueConnectionOptions options, Context context,
                            Handler<AsyncResult<KeyValueProvider>> handler) {
        Objects.requireNonNull(handler, "Key-value build handler is required");
        complete(CompletableFuture.completedFuture(options).thenComposeAsync(settings ->
                connect(Objects.requireNonNull(settings, "Key-value connection options are required"), context)),
                context, handler);
    }

    private static CompletionStage<KeyValueProvider> connect(KeyValueConnectionOptions options, Context context) {
        Duration timeout = options.timeout();
        var endpoint = RedisURI.Builder.redis(options.host(), options.port())
                .withSsl(options.tls()).withTimeout(timeout);
        if (options.tls()) endpoint.withVerifyPeer(SslVerifyMode.FULL);
        if (options.username() != null) endpoint.withAuthentication(options.username(), options.password().toCharArray());
        else if (options.password() != null) endpoint.withPassword(options.password().toCharArray());

        var client = RedisClient.create();
        try {
            client.setOptions(ClientOptions.builder()
                    .protocolVersion(ProtocolVersion.RESP2)
                    .autoReconnect(false)
                    .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
                    .requestQueueSize(MAX_PENDING_OPERATIONS)
                    .socketOptions(SocketOptions.builder().connectTimeout(timeout).build())
                    .timeoutOptions(TimeoutOptions.enabled(timeout))
                    .build());
            return client.connectAsync(StringCodec.UTF8, endpoint.build())
                    .<CompletionStage<KeyValueProvider>>handle((connection, error) ->
                            error == null
                                    ? CompletableFuture.completedFuture(new RedisKeyValueProvider(
                                            client, connection, context, timeout.toMillis()))
                                    : closeAfterFailedConnect(client, timeout.toMillis(), error))
                    .thenCompose(Function.identity());
        } catch (RuntimeException | LinkageError error) {
            return closeAfterFailedConnect(client, timeout.toMillis(), error);
        }
    }

    private static CompletionStage<KeyValueProvider> closeAfterFailedConnect(RedisClient client, long timeout,
                                                                                Throwable error) {
        return stopClient(client, timeout).handle((ignored, cleanup) -> {
            throw combinedFailure(error, cleanup);
        });
    }

    @Override
    public void get(String key, Handler<AsyncResult<Optional<String>>> handler) {
        execute(commands -> commands.get(Objects.requireNonNull(key, "Key is required")).thenApply(Optional::ofNullable),
                handler);
    }

    @Override
    public void put(String key, String value, Duration ttl, Handler<AsyncResult<Void>> handler) {
        execute(commands -> commands.set(Objects.requireNonNull(key, "Key is required"),
                Objects.requireNonNull(value, "Value is required"), expiry(ttl)).thenApply(reply -> null), handler);
    }

    @Override
    public void putIfAbsent(String key, String value, Duration ttl, Handler<AsyncResult<Boolean>> handler) {
        execute(commands -> commands.set(Objects.requireNonNull(key, "Key is required"),
                Objects.requireNonNull(value, "Value is required"), expiry(ttl).nx()).thenApply("OK"::equals), handler);
    }

    private static SetArgs expiry(Duration ttl) {
        long millis = Objects.requireNonNull(ttl, "TTL is required").toMillis();
        if (millis <= 0) throw new IllegalArgumentException("TTL must be at least 1 ms");
        return SetArgs.Builder.px(millis);
    }

    private <T> void execute(Function<RedisAsyncCommands<String, String>, CompletionStage<T>> command,
                             Handler<AsyncResult<T>> handler) {
        Objects.requireNonNull(handler, "Key-value result handler is required");
        if (closing != null) {
            handler.handle(Future.failedFuture(new IllegalStateException("Key-value provider is closed")));
            return;
        }
        if (!pendingReplies.tryAcquire()) {
            handler.handle(Future.failedFuture(new RejectedExecutionException("Key-value callback capacity is full")));
            return;
        }
        CompletionStage<T> result;
        try {
            if (closing != null) throw new IllegalStateException("Key-value provider is closed");
            result = command.apply(connection.async());
        } catch (RuntimeException | LinkageError error) {
            result = CompletableFuture.failedFuture(error);
        }
        complete(result, context, reply -> {
            pendingReplies.release();
            handler.handle(reply);
        });
    }

    @Override
    public void close(Handler<AsyncResult<Void>> handler) {
        Objects.requireNonNull(handler, "Key-value close handler is required");
        complete(beginClose(), context, handler);
    }

    private synchronized CompletionStage<Void> beginClose() {
        if (closing == null) {
            closing = CompletableFuture.completedFuture(null)
                    .thenComposeAsync(ignored -> connection.closeAsync())
                    .handle((ignored, error) -> error)
                    .thenCompose(error -> stopClient(client, shutdownTimeoutMillis).handle((ignored, cleanup) -> {
                        if (error != null || cleanup != null) throw combinedFailure(error, cleanup);
                        return null;
                    }));
        }
        return closing;
    }

    private static CompletionStage<Void> stopClient(RedisClient client, long timeout) {
        return CompletableFuture.completedFuture(null)
                .thenComposeAsync(ignored -> client.shutdownAsync(0, timeout, TimeUnit.MILLISECONDS));
    }

    private static CompletionException combinedFailure(Throwable error, Throwable cleanup) {
        Throwable failure = originalCause(error == null ? cleanup : error);
        Throwable cleanupCause = originalCause(cleanup);
        if (cleanupCause != null && cleanupCause != failure) failure.addSuppressed(cleanupCause);
        return new CompletionException(failure);
    }

    private static Throwable originalCause(Throwable error) {
        return error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
    }

    private static <T> void complete(CompletionStage<T> operation, Context context, Handler<AsyncResult<T>> handler) {
        String trace = TraceContext.current();
        operation.whenCompleteAsync((value, error) -> {
            AsyncResult<T> result = error == null ? Future.succeededFuture(value) : Future.failedFuture(originalCause(error));
            Runnable reply = () -> {
                try (var ignored = TraceContext.enter(trace)) {
                    handler.handle(result);
                }
            };
            if (context != null) {
                try {
                    context.runOnContext(ignored -> reply.run());
                    return;
                } catch (RejectedExecutionException unavailable) {
                    // The driver result is still available when the context has stopped.
                }
            }
            reply.run();
        });
    }

    @Override
    public Context getContext() {
        return context;
    }

    @Override
    public void setContext(Context context) {
        this.context = context;
    }
}
