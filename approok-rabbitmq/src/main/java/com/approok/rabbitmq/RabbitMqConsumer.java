package com.approok.rabbitmq;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Objects;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

import com.approok.core.async.Future;
import com.approok.core.async.Promise;
import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Delivery;

/** Owns one consumer channel and the bounded set of queued and active deliveries. */
final class RabbitMqConsumer implements RabbitMqSubscription {
    private final RabbitMqClient client;
    private final String name;
    private final RabbitMqConfig.Subscription options;
    private final Function<RabbitMqDelivery, Future<Void>> handler;
    private final Promise<Void> completion = Promise.promise();
    private final ArrayDeque<Delivery> waiting = new ArrayDeque<>();

    private Receiving receiving;
    private boolean cancelling;
    private boolean finished;
    private ScheduledFuture<?> cancelDeadline;

    RabbitMqConsumer(RabbitMqClient client, String name, RabbitMqConfig.Subscription options,
            Function<RabbitMqDelivery, Future<Void>> handler) {
        this.client = client;
        this.name = name;
        this.options = options;
        this.handler = handler;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public Future<Void> cancel() {
        client.execute(this::beginCancel);
        return completion();
    }

    @Override
    public Future<Void> completion() {
        return completion.future();
    }

    boolean isCancelling() {
        return cancelling;
    }

    void open() throws IOException {
        long epoch = client.epoch();
        var channel = client.openChannel();
        try {
            channel.basicQos(options.prefetch());
            String tag = channel.basicConsume(options.queue(), false,
                    (ignored, delivery) -> client.execute(() -> arrived(channel, delivery)),
                    ignored -> client.execute(() -> brokerCancelled(channel)));
            channel.addShutdownListener(cause -> client.execute(() -> {
                if (isReceiving(channel) && client.isCurrent(receiving.epoch) && !cause.isHardError() && !cancelling) {
                    finish(cause);
                }
            }));
            if (!client.isCurrent(epoch) || !channel.isOpen()) {
                throw new IOException("RabbitMQ connection changed while opening subscription " + name);
            }
            receiving = new Receiving(channel, epoch, tag);
        } catch (IOException | RuntimeException failure) {
            RabbitMqClient.abort(channel);
            throw failure;
        }
    }

    void disconnect() {
        if (cancelling) {
            finish(null);
        } else {
            releaseChannel();
        }
    }

    private void releaseChannel() {
        var previous = receiving;
        receiving = null;
        waiting.clear();
        if (previous != null) {
            previous.detached = true;
            if (!client.isClosing()) {
                RabbitMqClient.abort(previous.channel);
            }
        }
    }

    void beginCancel() {
        if (cancelling || finished) {
            return;
        }
        cancelling = true;
        waiting.clear();
        if (receiving == null || receiving.active == 0) {
            finish(null);
            return;
        }
        if (!client.isClosing()) {
            cancelDeadline = client.schedule(() -> finish(null), client.shutdownTimeoutMillis(), TimeUnit.MILLISECONDS);
        }
        try {
            // Allow current handlers to settle while the broker stops delivery. A CancelOk
            // round trip would block the same thread that enforces the drain deadline.
            receiving.channel.asyncRpc(new AMQP.Basic.Cancel.Builder().consumerTag(receiving.tag).nowait().build());
        } catch (IOException | RuntimeException failure) {
            finish(failure);
        }
    }

    void finish(Throwable failure) {
        if (finished) {
            return;
        }
        finished = true;
        if (cancelDeadline != null) {
            cancelDeadline.cancel(false);
        }
        releaseChannel();
        if (failure == null) {
            client.succeed(completion, null);
        } else {
            client.fail(completion, failure);
        }
        client.consumerStopped(this);
    }

    private void brokerCancelled(Channel channel) {
        if (isReceiving(channel) && !cancelling) {
            finish(new IOException("RabbitMQ cancelled subscription " + name));
        }
    }

    private boolean isReceiving(Channel channel) {
        return receiving != null && receiving.channel == channel;
    }

    private void arrived(Channel channel, Delivery delivery) {
        if (isReceiving(channel) && !cancelling && client.isCurrent(receiving.epoch)) {
            waiting.addLast(delivery);
            dispatch();
        }
    }

    private void dispatch() {
        var source = receiving;
        if (source == null || cancelling || !client.isCurrent(source.epoch)) {
            return;
        }
        while (source.active < options.concurrency() && !waiting.isEmpty()) {
            Delivery delivery = waiting.removeFirst();
            source.active++;
            try {
                client.context().runOnWorker(ignored -> handle(source, delivery));
            } catch (RuntimeException failure) {
                finish(failure);
                return;
            }
        }
    }

    private void handle(Receiving source, Delivery delivery) {
        if (source.detached || source.epoch != client.epoch()) {
            return;
        }
        long tag = delivery.getEnvelope().getDeliveryTag();
        Future<Void> result;
        try {
            result = Objects.requireNonNull(handler.apply(new RabbitMqDelivery(delivery)), "RabbitMQ handler result");
        } catch (RuntimeException failure) {
            client.execute(() -> settled(source, tag, false));
            return;
        }
        // Guard even a custom Future that reports twice or throws when registering its callback.
        var completed = new AtomicBoolean();
        try {
            result.onComplete(done -> {
                if (completed.compareAndSet(false, true)) {
                    client.execute(() -> settled(source, tag, done.succeeded()));
                }
            });
        } catch (RuntimeException failure) {
            if (completed.compareAndSet(false, true)) {
                client.execute(() -> settled(source, tag, false));
            }
        }
    }

    private void settled(Receiving source, long tag, boolean success) {
        if (source != receiving || !client.isCurrent(source.epoch)) {
            return;
        }
        source.active--;
        try {
            if (success) {
                source.channel.basicAck(tag, false);
            } else {
                source.channel.basicNack(tag, false, false);
            }
        } catch (IOException | RuntimeException failure) {
            if (client.isCurrent(source.epoch)) {
                finish(failure);
            }
            return;
        }
        if (cancelling && source.active == 0) {
            finish(null);
        } else {
            dispatch();
        }
    }

    /**
     * Tracks a broker delivery while its handler processes it.
     */
    private static final class Receiving {
        private final Channel channel;
        private final long epoch;
        private final String tag;
        private int active;
        private volatile boolean detached;

        private Receiving(Channel channel, long epoch, String tag) {
            this.channel = channel;
            this.epoch = epoch;
            this.tag = tag;
        }
    }
}
