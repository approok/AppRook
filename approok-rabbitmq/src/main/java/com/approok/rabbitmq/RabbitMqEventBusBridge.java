package com.approok.rabbitmq;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

import com.approok.core.async.Future;
import com.approok.core.async.Futures;
import com.approok.core.async.Promise;
import com.approok.core.eventbus.EventBus;
import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.json.JsonObject;

/**
 * Routes selected EventBus requests to RabbitMQ and publishes notifications after RabbitMQ
 * delivery handlers complete. The caller owns the connected client and closes the bridge first.
 */
public final class RabbitMqEventBusBridge {
    private static final String NOTIFICATION = "$rabbitmqNotification";

    private final RabbitMqClient client;
    private final EventBus bus;
    private final List<EventBus.ConsumerRegistration> registrations = new ArrayList<>();
    private final List<RabbitMqSubscription> subscriptions = new ArrayList<>();
    private final AtomicBoolean closing = new AtomicBoolean();
    private final Promise<Void> closed = Promise.promise();
    private volatile boolean accepting;

    private RabbitMqEventBusBridge(RabbitMqClient client) {
        this.client = client;
        bus = Objects.requireNonNull(client.context().eventBus(), "Deploy the AppRook EventBus first");
    }

    /**
     * Starts mapped routes after the supplied client connects. A failed start closes registrations
     * created by this call. Each notify mapping needs a handler keyed by its subscription name.
     * A successful handler acknowledges the delivery. A non-null result also produces a best-effort
     * EventBus notification, and a null result lets an idempotent handler suppress a repeat notice.
     *
     * @param client started RabbitMQ client belonging to a deployed AppRook context
     * @param config application.rabbitmq.eventBusBridge settings
     * @param handlers processing callbacks keyed by configured RabbitMQ subscription name
     * @return the bridge when its routes are ready, or a configuration or startup failure
     */
    public static Future<RabbitMqEventBusBridge> start(RabbitMqClient client, JsonObject config,
            Map<String, Function<RabbitMqDelivery, Future<JsonObject>>> handlers) {
        try {
            Objects.requireNonNull(client, "client");
            var routes = Routes.from(config, client.config(), Map.copyOf(handlers));
            if (!client.isReady()) {
                return Future.failedFuture("Start the RabbitMQ client before its EventBus bridge");
            }
            return new RabbitMqEventBusBridge(client).open(routes);
        } catch (RuntimeException failure) {
            return Future.failedFuture(failure);
        }
    }

    /**
     * Releases the owned request addresses and cancels the broker subscriptions. The shared
     * RabbitMQ client stays open and can be used by callers that do not need the bridge.
     *
     * @return completion of route cleanup or the first cleanup failure
     */
    public Future<Void> closeAsync() {
        if (closing.compareAndSet(false, true)) {
            accepting = false;
            List<Future<?>> cleanup = new ArrayList<>();
            for (var registration : registrations) {
                try {
                    registration.close();
                } catch (RuntimeException failure) {
                    cleanup.add(Future.failedFuture(failure));
                }
            }
            for (var subscription : subscriptions) {
                cleanup.add(subscription.cancel());
            }
            Futures.join(cleanup.toArray(Future<?>[]::new)).onComplete(done -> {
                if (done.succeeded()) {
                    closed.tryComplete();
                } else {
                    closed.tryFail(done.cause());
                }
            });
        }
        return closed.future();
    }

    private Future<RabbitMqEventBusBridge> open(Routes routes) {
        var started = Promise.<RabbitMqEventBusBridge>promise();
        try {
            for (var route : routes.publishes()) {
                registrations.add(bus.consumerExclusive(route.address(), request -> forward(route, request)));
            }
        } catch (RuntimeException failure) {
            failStart(started, failure);
            return started.future();
        }
        var pending = new ArrayList<Future<RabbitMqSubscription>>();
        for (var route : routes.notifications()) {
            pending.add(client.subscribe(route.subscription(), delivery -> process(route, delivery)));
        }
        Futures.join(pending.toArray(Future<?>[]::new)).onComplete(done -> {
            for (var subscription : pending) {
                if (subscription.succeeded()) {
                    subscriptions.add(subscription.result());
                }
            }
            if (done.failed()) {
                failStart(started, done.cause());
            } else {
                accepting = true;
                started.tryComplete(this);
            }
        });
        return started.future();
    }

    private void failStart(Promise<RabbitMqEventBusBridge> started, Throwable failure) {
        closeAsync().onComplete(cleanup -> {
            if (cleanup.failed() && cleanup.cause() != failure) {
                failure.addSuppressed(cleanup.cause());
            }
            started.tryFail(failure);
        });
    }

    private void forward(PublishRoute route, EventBusMessage request) {
        RabbitMqMessage message;
        try {
            JsonObject json = requestBody(request);
            // Notifications can be observed on clustered buses. Never publish one back to the broker.
            if (Boolean.TRUE.equals(json.getValue(NOTIFICATION))) {
                if (request.isLocal()) {
                    replyFailure(request, "RabbitMQ processing notifications are not publish requests");
                }
                return;
            }
            if (!accepting) {
                replyFailure(request, "RabbitMQ bridge is not accepting requests");
                return;
            }
            String id = RabbitMqConfig.string(json, route.messageIdField(), null);
            message = RabbitMqMessage.json(id, json);
        } catch (RuntimeException invalidRequest) {
            replyFailure(request, "Expected a JSON object with a valid RabbitMQ message ID in " + route.messageIdField());
            return;
        }
        client.publish(route.publisher(), message).onComplete(done -> {
            if (done.failed()) {
                String detail = done.cause() instanceof RabbitMqPublishException publishFailure
                        ? " (" + publishFailure.reason() + ")" : "";
                replyFailure(request, "RabbitMQ publish failed" + detail);
                return;
            }
            var receipt = done.result();
            try {
                request.replySuccess(new JsonObject()
                        .put("messageId", receipt.messageId())
                        .put("exchange", receipt.exchange())
                        .put("routingKey", receipt.routingKey()));
            } catch (RuntimeException failure) {
                client.context().logger().warn("Could not reply to RabbitMQ bridge request: "
                        + failure.getClass().getSimpleName());
            }
        });
    }

    private void replyFailure(EventBusMessage request, String reason) {
        try {
            request.replyFail(reason);
        } catch (RuntimeException failure) {
            client.context().logger().warn("Could not reply to RabbitMQ bridge request: "
                    + failure.getClass().getSimpleName());
        }
    }

    private static JsonObject requestBody(EventBusMessage request) {
        var payload = request.getMessageBody();
        if (payload == null) {
            throw new IllegalArgumentException("Missing bridge request body");
        }
        try {
            return new JsonObject(payload.toString());
        } finally {
            payload.release();
        }
    }

    private Future<Void> process(NotifyRoute route, RabbitMqDelivery delivery) {
        var processed = Promise.<Void>promise();
        route.handler().apply(delivery).onComplete(done -> {
            if (done.failed()) {
                processed.tryFail(done.cause());
            } else if (processed.tryComplete() && done.result() != null) {
                notifyProcessed(route.address(), delivery, done.result());
            }
        });
        return processed.future();
    }

    private void notifyProcessed(String address, RabbitMqDelivery delivery, JsonObject result) {
        try {
            client.context().runOnContext(ignored -> {
                try {
                    var notice = new JsonObject().put(NOTIFICATION, true)
                            .put("messageId", delivery.messageId())
                            .put("exchange", delivery.exchange())
                            .put("routingKey", delivery.routingKey())
                            .put("redelivered", delivery.redelivered())
                            .put("result", result);
                    bus.publish(address, notice);
                } catch (RuntimeException failure) {
                    client.context().logger().warn("Could not publish RabbitMQ processing notification: "
                            + failure.getClass().getSimpleName());
                }
            });
        } catch (RejectedExecutionException stoppedContext) {
            // Business work already completed. A stopping context cannot accept its notice.
        }
    }

    /**
     * Associates an event bus address with a configured RabbitMQ publisher.
     */
    private record PublishRoute(String address, String publisher, String messageIdField) {}

    /**
     * Associates a RabbitMQ subscription with its event bus completion address.
     */
    private record NotifyRoute(String subscription, String address,
            Function<RabbitMqDelivery, Future<JsonObject>> handler) {}

    /**
     * Groups the publish and notification routes used by the bridge.
     */
    private record Routes(List<PublishRoute> publishes, List<NotifyRoute> notifications) {
        private static Routes from(JsonObject json, RabbitMqConfig config,
                Map<String, Function<RabbitMqDelivery, Future<JsonObject>>> handlers) {
            Objects.requireNonNull(json, "application.rabbitmq.eventBusBridge");
            var publishes = new ArrayList<PublishRoute>();
            var notifications = new ArrayList<NotifyRoute>();
            JsonObject outgoing = json.containsKey("publish") ? RabbitMqConfig.object(json, "publish") : new JsonObject();
            JsonObject incoming = json.containsKey("notify") ? RabbitMqConfig.object(json, "notify") : new JsonObject();
            for (String address : outgoing.fieldNames()) {
                var route = RabbitMqConfig.object(outgoing, address);
                String publisher = RabbitMqConfig.required(RabbitMqConfig.string(route, "publisher", null), "publisher");
                String field = RabbitMqConfig.required(
                        RabbitMqConfig.string(route, "messageIdField", "messageId"), "messageIdField");
                if (!config.publishers.containsKey(publisher)) {
                    throw new IllegalArgumentException("Unknown RabbitMQ publisher " + publisher);
                }
                publishes.add(new PublishRoute(RabbitMqConfig.required(address, "publish address"), publisher, field));
            }
            for (String subscription : incoming.fieldNames()) {
                String address = RabbitMqConfig.required(RabbitMqConfig.string(incoming, subscription, null),
                        "notification address");
                if (outgoing.containsKey(address)) {
                    throw new IllegalArgumentException("RabbitMQ request and notification cannot share " + address);
                }
                if (!config.subscriptions.containsKey(subscription)) {
                    throw new IllegalArgumentException("Unknown RabbitMQ subscription " + subscription);
                }
                var handler = handlers.get(subscription);
                if (handler == null) {
                    throw new IllegalArgumentException("Missing RabbitMQ handler for " + subscription);
                }
                notifications.add(new NotifyRoute(subscription, address, handler));
            }
            if (publishes.isEmpty() && notifications.isEmpty()) {
                throw new IllegalArgumentException("Configure at least one RabbitMQ EventBus route");
            }
            return new Routes(publishes, notifications);
        }
    }
}
