package com.approok.mqtt;

import static java.util.concurrent.TimeUnit.MILLISECONDS;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Function;
import java.util.function.Supplier;

import com.approok.core.Context;
import com.approok.core.async.Future;
import com.approok.core.async.Promise;
import com.hivemq.client.mqtt.datatypes.MqttTopic;
import com.hivemq.client.mqtt.datatypes.MqttTopicFilter;
import com.hivemq.client.mqtt.lifecycle.MqttClientDisconnectedContext;
import com.hivemq.client.mqtt.lifecycle.MqttDisconnectSource;
import com.hivemq.client.mqtt.mqtt5.exceptions.Mqtt5DisconnectException;
import com.hivemq.client.mqtt.mqtt5.message.disconnect.Mqtt5DisconnectReasonCode;

import io.netty.channel.EventLoop;

/** Async MQTT client bound to an AppRook context. One instance has one lifecycle and one client ID. */
public final class MqttClient {
    private final Context context;
    private final EventLoop owner;
    private final MqttConfig config;
    private final Semaphore publishSlots;
    private final Promise<Void> start = Promise.promise();
    private final Promise<Void> closed = Promise.promise();
    private final Promise<Void> completion = Promise.promise();
    private final LongAdder droppedQos0 = new LongAdder();
    private final ArrayDeque<Runnable> workerQueue = new ArrayDeque<>();
    private int workerWakeups;

    // Socket callbacks run on the driver loop. All subscription and operation state belongs to owner.
    private volatile Link wire;
    private volatile boolean everConnected;
    private volatile boolean stopping;
    private final LinkedHashMap<String, Registration> registrations = new LinkedHashMap<>();
    private final Set<Pending> pendingPublishes = new HashSet<>();
    private MqttTransport transport;
    private Link link;
    private CompletableFuture<Boolean> retryGate;
    private ScheduledFuture<?> shutdownDeadline;
    private Throwable terminalError;
    private boolean started;
    private boolean connecting;
    private boolean disconnecting;
    private boolean finished;

    private MqttClient(Context context, MqttConfig config) {
        this.context = Objects.requireNonNull(context, "context");
        this.config = Objects.requireNonNull(config, "config");
        owner = context.getContextEventLoopGroup().next();
        publishSlots = new Semaphore(config.limits().maxPendingPublishes());
    }

    private MqttTransport.Events transportEvents() {
        return new MqttTransport.Events() {
            @Override
            public void connected(boolean sessionPresent) {
                var connection = new Link(config.limits().maxPendingDeliveries());
                wire = connection;
                everConnected = true;
                owner.execute(() -> onConnected(connection, sessionPresent));
            }

            @Override
            public void disconnected(MqttClientDisconnectedContext event) {
                Link previous = wire;
                wire = null;
                boolean retry = everConnected && !stopping && event.getSource() != MqttDisconnectSource.USER
                        && !sessionTakenOver(event.getCause());
                CompletableFuture<Boolean> gate = retry ? new CompletableFuture<>() : null;
                int attempt = event.getReconnector().getAttempts();
                if (gate != null) {
                    var reconnect = event.getReconnector();
                    reconnect.resubscribeIfSessionExpired(false).republishIfSessionExpired(false)
                            .reconnectWhen(gate, (allow, failure) -> {
                                boolean shouldReconnect = failure == null && allow;
                                if (shouldReconnect && previous != null) {
                                    // The old channel is closed. Drain HiveMQ's local manual-ACK queue before its
                                    // next CONNECT so stale frames do not consume the next receive window.
                                    previous.acknowledgements.forEach(Runnable::run);
                                    previous.acknowledgements.clear();
                                }
                                reconnect.reconnect(shouldReconnect);
                            });
                }
                owner.execute(() -> onDisconnected(event.getCause(), gate, attempt));
            }

            @Override
            public void received(MqttTopic topic, int qos, boolean retained, Supplier<byte[]> payload,
                    Runnable acknowledge) {
                onReceive(topic, qos, retained, payload, acknowledge);
            }

            @Override
            public void receiveFailed(Throwable failure) {
                owner.execute(() -> stop(failure));
            }
        };
    }

    /**
     * Creates a client. The start future covers preparation of any configured PEM CA.
     *
     * @param context the AppRook runtime context
     * @param config the configuration to apply
     * @return the MQTT client to start
     */
    public static MqttClient create(Context context, MqttConfig config) {
        return new MqttClient(context, config);
    }

    /**
     * Connects once. Initial failures settle this future. Established connections recover
     * asynchronously.
     *
     * @return the future that reports the result of starting the connection
     */
    public Future<Void> start() {
        owner.execute(() -> {
            if (started || stopping) {
                return;
            }
            started = true;
            if (config.tls().caCertificate() == null) {
                prepareTransport();
            } else {
                try {
                    context.runOnWorker(ignored -> prepareTransport());
                } catch (RuntimeException failure) {
                    initialConnectFailed(failure);
                }
            }
        });
        return start.future();
    }

    private void prepareTransport() {
        MqttTransport prepared;
        try {
            prepared = MqttTransport.create(config, transportEvents());
        } catch (RuntimeException failure) {
            owner.execute(() -> initialConnectFailed(failure));
            return;
        }
        owner.execute(() -> connect(prepared));
    }

    private void connect(MqttTransport prepared) {
        if (stopping) {
            prepared.closeIngress();
            return;
        }
        transport = prepared;
        connecting = true;
        try {
            transport.connect().whenComplete((ignored, failure) -> {
                if (failure != null) {
                    owner.execute(() -> initialConnectFailed(unwrap(failure)));
                }
            });
        } catch (RuntimeException failure) {
            initialConnectFailed(failure);
        }
    }

    /**
     * Indicates whether a broker connection is available for new publishes.
     *
     * @return whether the broker connection is active
     */
    public boolean isConnected() {
        return wire != null && !stopping;
    }

    /**
     * Counts QoS 0 deliveries dropped while the client was at its receive limit.
     *
     * @return the number of QoS 0 messages dropped by the client
     */
    public long droppedQos0() {
        return droppedQos0.sum();
    }

    /**
     * Settles when the client closes. A delivery or lifecycle failure is observable here.
     *
     * @return the client's lifecycle completion future
     */
    public Future<Void> completion() {
        return completion.future();
    }

    /**
     * Publishes via a configured alias. The client does not queue new requests while disconnected.
     *
     * @param alias the configured name used to look up this entry
     * @param message the immutable payload to publish
     * @return a future with the publish receipt or failure
     */
    public Future<MqttPublishReceipt> publish(String alias, MqttMessage message) {
        Objects.requireNonNull(alias, "alias");
        Objects.requireNonNull(message, "message");
        var route = config.publishers().get(alias);
        if (route == null) {
            return Future.failedFuture(notSent("Unknown MQTT publisher alias " + alias));
        }
        Link connection = wire;
        if (connection == null || stopping) {
            return Future.failedFuture(notSent("MQTT client is disconnected"));
        }
        if (!publishSlots.tryAcquire()) {
            return Future.failedFuture(notSent("MQTT pending publish limit reached"));
        }
        var pending = new Pending();
        try {
            owner.execute(() -> send(connection, route, message, pending));
        } catch (RuntimeException failure) {
            publishSlots.release();
            pending.result.tryFail(failure);
        }
        return pending.result.future();
    }

    /**
     * Registers the handler, optionally before start. Its future resolves on SUBACK.
     * The worker can receive a retained or resumed delivery while SUBACK is pending.
     *
     * @param alias the configured name used to look up this entry
     * @param handler the callback to invoke for this operation
     * @return a future for the subscription or a failure to register it
     */
    public Future<MqttSubscription> subscribe(String alias, Function<MqttDelivery, Future<Void>> handler) {
        Objects.requireNonNull(alias, "alias");
        Objects.requireNonNull(handler, "handler");
        var route = config.subscriptions().get(alias);
        if (route == null) {
            return Future.failedFuture("Unknown MQTT subscription alias " + alias);
        }
        var registration = new Registration(alias, route, handler);
        owner.execute(() -> {
            if (stopping) {
                registration.ready.tryFail("MQTT client is closing");
            } else if (registrations.putIfAbsent(alias, registration) != null) {
                registration.ready.tryFail("MQTT subscription is already registered: " + alias);
            } else if (link != null) {
                install(registration);
            }
        });
        return registration.ready.future();
    }

    /**
     * Stops admission and disconnects without unsubscribing. A persistent broker session is
     * retained.
     * Incomplete handlers are not awaited.
     *
     * @return the shutdown completion future
     */
    public Future<Void> closeAsync() {
        owner.execute(() -> stop(null));
        return closed.future();
    }

    private void onConnected(Link connection, boolean sessionPresent) {
        connecting = false;
        retryGate = null;
        if (stopping) {
            requestDisconnect();
            return;
        }
        link = connection;
        for (var registration : registrations.values()) {
            registration.installed = sessionPresent && registration.installed;
            if (!registration.installed) {
                install(registration);
            }
        }
        start.tryComplete();
    }

    private void onDisconnected(Throwable cause, CompletableFuture<Boolean> gate, int attempt) {
        link = null;
        clearWorkerQueue();
        for (var pending : pendingPublishes) {
            pending.failUnknown("MQTT connection lost before the publish completed", cause);
        }
        for (var registration : registrations.values()) {
            if (registration.operation != null) {
                // SUBSCRIBE or UNSUBSCRIBE may have crossed the wire. Reconcile the desired filter on recovery.
                registration.installed = false;
                registration.operation.close(cause);
                registration.operation = null;
            }
        }
        if (stopping) {
            if (gate != null) {
                gate.complete(false);
            }
            if (!disconnecting) {
                finishStop(null);
            }
        } else if (gate == null) {
            connecting = false;
            stop(cause);
        } else {
            retryGate = gate;
            long delay = 250L << Math.min(attempt, 5);
            owner.schedule(() -> gate.complete(!stopping), delay, MILLISECONDS);
        }
    }

    private void initialConnectFailed(Throwable failure) {
        connecting = false;
        if (stopping) {
            if (wire == null) {
                finishStop(null);
            }
        } else {
            stop(failure);
        }
    }

    private void send(Link connection, MqttConfig.Publisher route, MqttMessage message, Pending pending) {
        if (link != connection || wire != connection || stopping) {
            publishSlots.release();
            pending.result.tryFail(notSent("MQTT client disconnected before the publish started"));
            return;
        }
        pendingPublishes.add(pending);
        pending.deadline = owner.schedule(() -> pending.failUnknown("MQTT publish timed out", null),
                config.publishTimeoutMillis(), MILLISECONDS);
        try {
            transport.publish(route, message).whenComplete((receipt, failure) ->
                    owner.execute(() -> settlePublish(pending, receipt, failure)));
        } catch (RuntimeException failure) {
            settlePublish(pending, null, failure);
        }
    }

    private void settlePublish(Pending pending, MqttPublishReceipt receipt, Throwable failure) {
        pendingPublishes.remove(pending);
        pending.deadline.cancel(false);
        publishSlots.release();
        if (failure == null) {
            pending.result.tryComplete(receipt);
        } else if (unwrap(failure) instanceof MqttPublishException rejection) {
            pending.result.tryFail(rejection);
        } else {
            pending.failUnknown("MQTT publish did not complete", unwrap(failure));
        }
    }

    private void install(Registration registration) {
        Link connection = link;
        if (connection == null || connection != wire || registration.operation != null) {
            return;
        }
        var operation = new Control(null);
        registration.operation = operation;
        try {
            transport.subscribe(registration.route).whenComplete((ack, failure) -> owner.execute(() -> {
                if (!operationComplete(registration, operation, connection)) {
                    return;
                }
                if (failure == null) {
                    registration.installed = true;
                    registration.ready.tryComplete(registration.handle);
                } else {
                    registrations.remove(registration.handle.alias());
                    registration.end(unwrap(failure));
                }
            }));
        } catch (RuntimeException failure) {
            registrations.remove(registration.handle.alias());
            registration.end(failure);
        }
    }

    private Future<Void> cancel(Registration registration) {
        Promise<Void> result = Promise.promise();
        owner.execute(() -> {
            if (registrations.get(registration.handle.alias()) != registration) {
                result.tryComplete();
                return;
            }
            Link connection = link;
            if (connection == null || connection != wire || stopping || registration.operation != null) {
                result.tryFail("MQTT subscription cannot be cancelled while it is changing or disconnected");
                return;
            }
            var operation = new Control(result);
            registration.operation = operation;
            try {
                transport.unsubscribe(registration.route).whenComplete((ack, failure) -> owner.execute(() -> {
                    if (!operationComplete(registration, operation, connection)) {
                        return;
                    }
                    if (failure != null) {
                        result.tryFail(unwrap(failure));
                        return;
                    }
                    registrations.remove(registration.handle.alias());
                    registration.end(null);
                    result.tryComplete();
                }));
            } catch (RuntimeException failure) {
                registration.operation = null;
                operation.close(failure);
            }
        });
        return result.future();
    }

    private boolean operationComplete(Registration registration, Control operation, Link connection) {
        if (registration.operation != operation || link != connection || wire != connection || stopping) {
            return false;
        }
        operation.deadline.cancel(false);
        registration.operation = null;
        return true;
    }

    private void onReceive(MqttTopic topic, int qos, boolean retained, Supplier<byte[]> payload, Runnable acknowledge) {
        Link connection = wire;
        if (connection == null || stopping) {
            return;
        }
        // Reserve before enqueueing on the AppRook loop. Network ingress cannot fill that queue unboundedly.
        if (!connection.deliveries.tryAcquire()) {
            if (qos == 0) {
                droppedQos0.increment();
            } else if (connection.overflow.compareAndSet(false, true)) {
                owner.execute(() -> {
                    if (link == connection && wire == connection) {
                        stop(new IllegalStateException("MQTT pending delivery limit reached for a reliable message"));
                    }
                });
            }
            return;
        }
        if (qos != 0) {
            connection.acknowledgements.add(acknowledge);
        }
        owner.execute(() -> dispatch(connection, topic, qos, retained, payload, acknowledge));
    }

    private void dispatch(Link connection, MqttTopic topic, int qos, boolean retained, Supplier<byte[]> payload,
            Runnable acknowledge) {
        if (link != connection || wire != connection || stopping) {
            connection.deliveries.release();
            return;
        }
        var handlers = new ArrayList<Function<MqttDelivery, Future<Void>>>();
        boolean systemTopic = topic.toString().startsWith("$");
        for (var registration : registrations.values()) {
            if ((!systemTopic || !registration.rootWildcard) && registration.filter.matches(topic)) {
                handlers.add(registration.handler);
            }
        }
        var delivery = new Incoming(connection, qos, acknowledge, handlers.size());
        if (handlers.isEmpty()) {
            delivery.finish(null);
            return;
        }
        try {
            enqueueWorker(() -> {
                if (wire != connection || stopping) {
                    return;
                }
                try {
                    invokeHandlers(delivery, handlers,
                            new MqttDelivery(topic.toString(), qos, retained, MqttMessage.bytes(payload.get())));
                } catch (RuntimeException failure) {
                    owner.execute(() -> delivery.finish(failure));
                }
            });
        } catch (RuntimeException failure) {
            delivery.finish(failure);
        }
    }

    private void enqueueWorker(Runnable delivery) {
        synchronized (workerQueue) {
            workerQueue.addLast(delivery);
            if (workerWakeups < workerQueue.size()) {
                workerWakeups++;
                try {
                    context.runOnWorker(ignored -> runQueuedDelivery());
                } catch (RuntimeException failure) {
                    workerWakeups--;
                    workerQueue.removeLast();
                    throw failure;
                }
            }
        }
    }

    private void runQueuedDelivery() {
        Runnable delivery;
        synchronized (workerQueue) {
            workerWakeups--;
            delivery = workerQueue.pollFirst();
        }
        if (delivery != null) {
            delivery.run();
        }
    }

    private void clearWorkerQueue() {
        synchronized (workerQueue) {
            // Scheduled wakeups hold no payload and can take work from the next connection.
            workerQueue.clear();
        }
    }

    private void invokeHandlers(Incoming incoming, List<Function<MqttDelivery, Future<Void>>> handlers,
            MqttDelivery delivery) {
        try {
            for (var handler : handlers) {
                if (wire != incoming.connection || stopping) {
                    return;
                }
                Objects.requireNonNull(handler.apply(delivery), "MQTT handler returned null")
                        .onComplete(result -> owner.execute(() -> incoming.finish(result.cause())));
            }
        } catch (Throwable failure) {
            owner.execute(() -> incoming.finish(failure));
        }
    }

    private void stop(Throwable failure) {
        if (stopping) {
            return;
        }
        stopping = true;
        terminalError = failure;
        link = null;
        clearWorkerQueue();
        Throwable reason = failure == null ? new IllegalStateException("MQTT client closed") : failure;
        start.tryFail(reason);
        registrations.values().forEach(registration -> registration.end(failure));
        registrations.clear();
        pendingPublishes.forEach(pending -> pending.failUnknown("MQTT client closed before the publish completed", reason));
        shutdownDeadline = owner.schedule(() -> finishStop(new TimeoutException("MQTT shutdown timed out")),
                config.shutdownTimeoutMillis(), MILLISECONDS);
        if (wire != null) {
            requestDisconnect();
        } else if (retryGate != null) {
            if (retryGate.complete(false)) {
                finishStop(null);
            }
        } else if (!connecting) {
            finishStop(null);
        }
    }

    private void requestDisconnect() {
        if (!disconnecting) {
            disconnecting = true;
            transport.disconnect().whenComplete((ignored, error) ->
                    owner.execute(() -> finishStop(error == null ? null : unwrap(error))));
        }
    }

    private void finishStop(Throwable failure) {
        if (finished) {
            return;
        }
        finished = true;
        if (transport != null) {
            transport.closeIngress();
        }
        shutdownDeadline.cancel(false);
        if (failure == null) {
            closed.tryComplete();
        } else {
            closed.tryFail(failure);
        }
        Throwable outcome = terminalError == null ? failure : terminalError;
        if (outcome == null) {
            completion.tryComplete();
        } else {
            completion.tryFail(outcome);
        }
    }

    private static boolean sessionTakenOver(Throwable failure) {
        return failure instanceof Mqtt5DisconnectException disconnect
                && disconnect.getMqttMessage().getReasonCode() == Mqtt5DisconnectReasonCode.SESSION_TAKEN_OVER;
    }

    private static MqttPublishException notSent(String message) {
        return new MqttPublishException(MqttPublishException.Outcome.NOT_SENT, message, null, OptionalInt.empty());
    }

    private static Throwable unwrap(Throwable failure) {
        return failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure;
    }

    /**
     * Associates the active transport connection with its generation in the client.
     */
    private static final class Link {
        private final Semaphore deliveries;
        private final Set<Runnable> acknowledgements = ConcurrentHashMap.newKeySet();
        private final AtomicBoolean overflow = new AtomicBoolean();

        private Link(int limit) {
            deliveries = new Semaphore(limit);
        }
    }

    /**
     * Tracks an incoming delivery until the handler reports its outcome.
     */
    private final class Incoming {
        private final Link connection;
        private final int qos;
        private final Runnable acknowledge;
        private int remaining;
        private boolean done;

        private Incoming(Link connection, int qos, Runnable acknowledge, int remaining) {
            this.connection = connection;
            this.qos = qos;
            this.acknowledge = acknowledge;
            this.remaining = remaining;
        }

        private void finish(Throwable failure) {
            if (done || (failure == null && --remaining > 0)) {
                return;
            }
            done = true;
            try {
                if (link == connection && wire == connection && !stopping) {
                    if (failure != null) {
                        stop(new IllegalStateException("MQTT delivery handler failed", failure));
                    } else if (qos != 0) {
                        acknowledge.run();
                        connection.acknowledgements.remove(acknowledge);
                    }
                }
            } catch (RuntimeException error) {
                stop(error);
            } finally {
                connection.deliveries.release();
            }
        }
    }

    /**
     * Keeps the state and handler for a named MQTT subscription.
     */
    private final class Registration {
        private final MqttConfig.Subscription route;
        private final MqttTopicFilter filter;
        private final boolean rootWildcard;
        private final Function<MqttDelivery, Future<Void>> handler;
        private final Promise<MqttSubscription> ready = Promise.promise();
        private final Promise<Void> completion = Promise.promise();
        private final MqttSubscription handle;
        private boolean installed;
        private Control operation;

        private Registration(String alias, MqttConfig.Subscription route, Function<MqttDelivery, Future<Void>> handler) {
            this.route = route;
            filter = MqttTopicFilter.of(route.topicFilter());
            char first = route.topicFilter().charAt(0);
            rootWildcard = first == '+' || first == '#';
            this.handler = handler;
            handle = new MqttSubscription(alias, completion.future(), () -> cancel(this));
        }

        private void end(Throwable failure) {
            Throwable reason = failure == null ? new IllegalStateException("MQTT subscription closed") : failure;
            if (operation != null) {
                operation.close(reason);
                operation = null;
            }
            ready.tryFail(reason);
            if (failure == null) {
                completion.tryComplete();
            } else {
                completion.tryFail(failure);
            }
        }
    }

    /**
     * Tracks a pending MQTT subscription control operation.
     */
    private final class Control {
        private final Promise<Void> cancellation;
        private final ScheduledFuture<?> deadline;

        private Control(Promise<Void> cancellation) {
            this.cancellation = cancellation;
            deadline = owner.schedule(() -> stop(new TimeoutException("MQTT subscription operation timed out")),
                    config.connectTimeoutMillis(), MILLISECONDS);
        }

        private void close(Throwable failure) {
            deadline.cancel(false);
            if (cancellation != null) {
                cancellation.tryFail(failure);
            }
        }
    }

    /**
     * Tracks a publish until the broker responds or the operation fails.
     */
    private static final class Pending {
        private final Promise<MqttPublishReceipt> result = Promise.promise();
        private ScheduledFuture<?> deadline;

        private void failUnknown(String message, Throwable cause) {
            result.tryFail(new MqttPublishException(MqttPublishException.Outcome.UNKNOWN_OUTCOME, message, cause,
                    OptionalInt.empty()));
        }
    }
}
