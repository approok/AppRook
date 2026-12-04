package com.approok.rabbitmq;

import java.io.IOException;
import java.nio.file.Files;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

import com.approok.core.Context;
import com.approok.core.async.Future;
import com.approok.core.async.Promise;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import com.rabbitmq.client.Recoverable;
import com.rabbitmq.client.RecoveryListener;
import com.rabbitmq.client.impl.nio.NioParams;

/**
 * Application-owned RabbitMQ connection. Start it after AppRook deployment and await closeAsync
 * before shutting down the AppRook context. AMQP operations are serialized off the context.
 */
public final class RabbitMqClient {
    private final Context context;
    private final RabbitMqConfig config;
    private final ScheduledThreadPoolExecutor io;
    private final Promise<Void> started = Promise.promise();
    private final Promise<Void> stopped = Promise.promise();
    private final AtomicLong connectionEpoch = new AtomicLong();
    private final Map<String, RabbitMqConsumer> consumers = new LinkedHashMap<>();
    private final RabbitMqPublisher publisher;

    private Connection connection;
    private boolean starting;
    private volatile boolean closing;
    private ScheduledFuture<?> closeDeadline;
    private long closeByNanos;
    private volatile long readyEpoch = -1;

    private RabbitMqClient(Context context, RabbitMqConfig config) {
        this.context = Objects.requireNonNull(context, "context");
        this.config = Objects.requireNonNull(config, "config");
        this.io = new ScheduledThreadPoolExecutor(1,
                Thread.ofPlatform().daemon().name("approok-rabbitmq-io").factory());
        io.setRemoveOnCancelPolicy(true);
        io.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        publisher = new RabbitMqPublisher(this, config);
    }

    /**
     * Creates a client without opening the connection. Call {@link #start()} after the AppRook
     * runtime is deployed.
     *
     * @param context the AppRook runtime context
     * @param config the configuration to apply
     * @return the client to start and later close with {@link #closeAsync()}
     */
    public static RabbitMqClient create(Context context, RabbitMqConfig config) {
        return new RabbitMqClient(context, config);
    }

    /**
     * Opens the initial connection. Create a new client after an initial connection failure.
     *
     * @return the future that reports startup success or failure
     */
    public Future<Void> start() {
        if (closing || !execute(this::open)) {
            return Future.failedFuture(new IllegalStateException("RabbitMQ client is closed"));
        }
        return started.future();
    }

    /**
     * Whether the connection is available for new operations.
     *
     * @return whether the broker connection is ready for operations
     */
    public boolean isReady() {
        return readyEpoch == epoch();
    }

    /**
     * Publishes a persistent, mandatory message and awaits a broker confirm. Admission is bounded.
     * UNKNOWN means a publish may have reached RabbitMQ and should be retried only with a stable
     * ID.
     *
     * @param publisherName the configured publisher name
     * @param message the message carrying the operation's data
     * @return the publish receipt or failure, reported through a future
     */
    public Future<PublishReceipt> publish(String publisherName, RabbitMqMessage message) {
        return publisher.publish(publisherName, Objects.requireNonNull(message, "message"));
    }

    /**
     * Registers a named consumer and returns after RabbitMQ accepts it. A successful handler
     * future
     * acknowledges the delivery. A failed handler rejects it without requeue, using broker DLX
     * policy.
     *
     * @param name the name of the resource
     * @param handler the callback to invoke for this operation
     * @return a future for the active subscription
     */
    public Future<RabbitMqSubscription> subscribe(String name, Function<RabbitMqDelivery, Future<Void>> handler) {
        Objects.requireNonNull(name, "subscription name");
        Objects.requireNonNull(handler, "handler");
        var options = config.subscriptions.get(name);
        if (options == null) {
            return Future.failedFuture(new IllegalArgumentException("Unknown RabbitMQ subscription " + name));
        }
        var result = Promise.<RabbitMqSubscription>promise();
        if (!execute(() -> register(name, options, handler, result))) {
            fail(result, new IllegalStateException("RabbitMQ client is closed"));
        }
        return result.future();
    }

    /**
     * Stops admission, drains running consumer handlers up to the shutdown deadline and closes.
     *
     * @return the future that settles when shutdown completes
     */
    public Future<Void> closeAsync() {
        execute(this::beginClose);
        return stopped.future();
    }

    private void open() {
        if (starting || closing) {
            return;
        }
        starting = true;
        try {
            var connected = connectionFactory().newConnection("approok-rabbitmq");
            connection = connected;
            connected.addShutdownListener(cause -> {
                connectionEpoch.incrementAndGet();
                execute(() -> disconnected(connected, cause));
            });
            if (connected instanceof Recoverable recoverable) {
                recoverable.addRecoveryListener(new RecoveryListener() {
                    @Override
                    public void handleRecoveryStarted(Recoverable ignored) {}

                    @Override
                    public void handleRecovery(Recoverable ignored) {
                        long epoch = connectionEpoch.get();
                        execute(() -> recovered(connected, epoch));
                    }
                });
            }
            long epoch = epoch();
            publisher.open();
            if (!isCurrent(epoch)) {
                throw new IOException("RabbitMQ connection closed during startup");
            }
            readyEpoch = epoch;
            succeed(started, null);
        } catch (Exception failure) {
            fail(started, failure);
            beginClose();
        }
    }

    private void register(String name, RabbitMqConfig.Subscription options,
            Function<RabbitMqDelivery, Future<Void>> handler, Promise<RabbitMqSubscription> result) {
        if (!canPublish()) {
            fail(result, new IllegalStateException("RabbitMQ client is unavailable"));
            return;
        }
        if (consumers.containsKey(name)) {
            fail(result, new IllegalStateException("RabbitMQ subscription is already active: " + name));
            return;
        }
        var consumer = new RabbitMqConsumer(this, name, options, handler);
        try {
            consumer.open();
            consumers.put(name, consumer);
            succeed(result, consumer);
        } catch (Exception failure) {
            consumer.finish(failure);
            fail(result, failure);
        }
    }

    private void disconnected(Connection source, Throwable cause) {
        if (connection != source) {
            return;
        }
        publisher.disconnect(cause);
        for (var consumer : List.copyOf(consumers.values())) {
            consumer.disconnect();
        }
    }

    private void recovered(Connection source, long epoch) {
        if (connection != source || closing || !isCurrent(epoch)) {
            return;
        }
        // The driver restores the connection. Fresh channels give each callback a new owner.
        try {
            publisher.open();
        } catch (Exception failure) {
            if (isCurrent(epoch)) {
                context.logger().warn("Could not restore RabbitMQ publisher channel: " + failure.getClass().getSimpleName());
            }
        }
        for (var consumer : List.copyOf(consumers.values())) {
            if (!consumer.isCancelling() && isCurrent(epoch)) {
                try {
                    consumer.open();
                } catch (Exception failure) {
                    if (isCurrent(epoch)) {
                        consumer.finish(failure);
                    }
                }
            }
        }
        readyEpoch = epoch;
    }

    private void beginClose() {
        if (closing) {
            return;
        }
        closing = true;
        readyEpoch = -1;
        fail(started, new IllegalStateException("RabbitMQ client closed before startup"));
        long drainNanos = TimeUnit.MILLISECONDS.toNanos(config.shutdownTimeoutMillis);
        closeByNanos = System.nanoTime() + drainNanos;
        closeDeadline = schedule(this::finishClose, drainNanos, TimeUnit.NANOSECONDS);
        for (var consumer : List.copyOf(consumers.values())) {
            consumer.beginCancel();
        }
        if (consumers.isEmpty()) {
            finishClose();
        }
    }

    private void finishClose() {
        if (io.isShutdown()) {
            return;
        }
        // Shutdown before completing subscriptions to prevent a recursive close on the last one.
        io.shutdown();
        if (closeDeadline != null) {
            closeDeadline.cancel(false);
        }
        RuntimeException closeFailure = null;
        if (connection != null) {
            try {
                long remainingMillis = TimeUnit.NANOSECONDS.toMillis(closeByNanos - System.nanoTime());
                connection.abort((int) Math.max(1, remainingMillis));
            } catch (RuntimeException failure) {
                closeFailure = failure;
            } finally {
                connection = null;
            }
        }
        publisher.disconnect(new IOException("RabbitMQ client closed before confirmation"));
        for (var consumer : List.copyOf(consumers.values())) {
            consumer.finish(null);
        }
        if (closeFailure == null) {
            succeed(stopped, null);
        } else {
            fail(stopped, closeFailure);
        }
    }

    void consumerStopped(RabbitMqConsumer consumer) {
        consumers.remove(consumer.name(), consumer);
        if (closing && consumers.isEmpty()) {
            finishClose();
        }
    }

    boolean canPublish() {
        return isReady() && !closing && connection != null && connection.isOpen();
    }

    long epoch() {
        return connectionEpoch.get();
    }

    boolean isCurrent(long epoch) {
        return epoch == epoch() && connection != null && connection.isOpen();
    }

    Channel openChannel() throws IOException {
        Channel channel = connection.createChannel();
        if (channel == null) {
            throw new IOException("RabbitMQ channel limit reached");
        }
        return channel;
    }

    static void abort(Channel channel) {
        try {
            channel.abort();
        } catch (IOException | RuntimeException ignored) {
            // The broker returns unsettled deliveries when the channel or connection is gone.
        }
    }

    boolean execute(Runnable task) {
        try {
            io.execute(task);
            return true;
        } catch (RejectedExecutionException closed) {
            return false;
        }
    }

    ScheduledFuture<?> schedule(Runnable action, long delay, TimeUnit unit) {
        return io.schedule(action, delay, unit);
    }

    boolean isClosing() {
        return closing;
    }

    int shutdownTimeoutMillis() {
        return config.shutdownTimeoutMillis;
    }

    RabbitMqConfig config() {
        return config;
    }

    Context context() {
        return context;
    }

    <T> void succeed(Promise<T> promise, T value) {
        notifyContext(() -> promise.tryComplete(value));
    }

    void fail(Promise<?> promise, Throwable failure) {
        notifyContext(() -> promise.tryFail(failure));
    }

    private void notifyContext(Runnable completion) {
        try {
            context.runOnContext(ignored -> completion.run());
        } catch (RejectedExecutionException stoppedContext) {
            completion.run();
        }
    }

    private ConnectionFactory connectionFactory() throws Exception {
        var factory = new ConnectionFactory();
        factory.setHost(config.host);
        factory.setPort(config.port);
        factory.setVirtualHost(config.virtualHost);
        factory.setUsername(config.username);
        factory.setPassword(config.password());
        factory.setConnectionTimeout(config.connectTimeoutMillis);
        factory.setHandshakeTimeout(config.connectTimeoutMillis);
        factory.setChannelRpcTimeout(config.connectTimeoutMillis);
        factory.setShutdownTimeout(config.shutdownTimeoutMillis);
        factory.setRequestedHeartbeat(30);
        factory.setAutomaticRecoveryEnabled(true);
        factory.setTopologyRecoveryEnabled(false);
        factory.setNetworkRecoveryInterval((long) config.recoveryIntervalMillis);
        factory.setThreadFactory(Thread.ofPlatform().daemon().name("approok-rabbitmq-driver-", 0).factory());
        factory.useNio();
        factory.setNioParams(new NioParams().setWriteEnqueuingTimeoutInMs(config.publishTimeoutMillis));
        if (config.tls) {
            factory.useSslProtocol(sslContext());
            factory.enableHostnameVerification();
        }
        return factory;
    }

    private SSLContext sslContext() throws Exception {
        if (config.caFile == null) {
            return SSLContext.getDefault();
        }
        var trust = KeyStore.getInstance(KeyStore.getDefaultType());
        trust.load(null, null);
        try (var input = Files.newInputStream(config.caFile)) {
            var certificates = CertificateFactory.getInstance("X.509").generateCertificates(input);
            if (certificates.isEmpty()) {
                throw new IOException("RabbitMQ TLS CA file contains no certificates");
            }
            int index = 0;
            for (var certificate : certificates) {
                trust.setCertificateEntry("rabbitmq-ca-" + index++, certificate);
            }
        }
        var trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trustManagers.init(trust);
        var ssl = SSLContext.getInstance("TLS");
        ssl.init(null, trustManagers.getTrustManagers(), null);
        return ssl;
    }
}
