package com.approok.rabbitmq;

import static com.approok.rabbitmq.RabbitMqPublishException.Reason.NACKED;
import static com.approok.rabbitmq.RabbitMqPublishException.Reason.OVERLOADED;
import static com.approok.rabbitmq.RabbitMqPublishException.Reason.UNAVAILABLE;
import static com.approok.rabbitmq.RabbitMqPublishException.Reason.UNKNOWN;
import static com.approok.rabbitmq.RabbitMqPublishException.Reason.UNROUTABLE;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import com.approok.core.async.Future;
import com.approok.core.async.Promise;
import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Return;

/** Owns the confirm channel and its pending publication IDs on the client I/O thread. */
final class RabbitMqPublisher {
    static final String PUBLISH_TOKEN = "x-approok-publish-token";

    private final RabbitMqClient client;
    private final RabbitMqConfig config;
    private final Semaphore capacity;
    private final TreeMap<Long, Pending> bySequence = new TreeMap<>();
    private final Map<String, Pending> byToken = new HashMap<>();
    private Channel channel;
    private long channelEpoch;

    RabbitMqPublisher(RabbitMqClient client, RabbitMqConfig config) {
        this.client = client;
        this.config = config;
        capacity = new Semaphore(config.maxPendingConfirms);
    }

    Future<PublishReceipt> publish(String name, RabbitMqMessage message) {
        var destination = config.publishers.get(Objects.requireNonNull(name, "publisher name"));
        if (destination == null) {
            return Future.failedFuture(new IllegalArgumentException("Unknown RabbitMQ publisher " + name));
        }
        if (!client.isReady()) {
            return Future.failedFuture(error(UNAVAILABLE, "RabbitMQ client is unavailable", null));
        }
        if (!capacity.tryAcquire()) {
            return Future.failedFuture(error(OVERLOADED, "RabbitMQ pending publication limit reached", null));
        }
        var result = Promise.<PublishReceipt>promise();
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(config.publishTimeoutMillis);
        if (!client.execute(() -> send(message, destination, deadline, result))) {
            fail(result, error(UNAVAILABLE, "RabbitMQ client is closed", null));
        }
        return result.future();
    }

    void open() throws IOException {
        long epoch = client.epoch();
        if (channel != null) {
            if (channel.isOpen() && channelEpoch == epoch) {
                return;
            }
            disconnect(new IOException("RabbitMQ publisher channel was replaced"));
        }
        var opened = client.openChannel();
        try {
            opened.confirmSelect();
            opened.addReturnListener(returned -> client.execute(() -> returned(opened, returned)));
            opened.addConfirmListener(
                    (sequence, multiple) -> client.execute(() -> confirmed(opened, sequence, multiple, true)),
                    (sequence, multiple) -> client.execute(() -> confirmed(opened, sequence, multiple, false)));
            opened.addShutdownListener(cause -> client.execute(() -> {
                if (channel == opened) {
                    disconnect(cause);
                }
            }));
            if (!client.isCurrent(epoch) || !opened.isOpen()) {
                throw new IOException("RabbitMQ publisher connection changed during channel setup");
            }
            channel = opened;
            channelEpoch = epoch;
        } catch (IOException | RuntimeException failure) {
            RabbitMqClient.abort(opened);
            throw failure;
        }
    }

    private void send(RabbitMqMessage message, RabbitMqConfig.Publisher target, long deadline,
            Promise<PublishReceipt> result) {
        if (!client.canPublish()) {
            fail(result, error(UNAVAILABLE, "RabbitMQ client is unavailable", null));
            return;
        }
        try {
            open();
        } catch (IOException | RuntimeException failure) {
            fail(result, error(UNAVAILABLE, "Could not open RabbitMQ publisher channel", failure));
            return;
        }
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) {
            fail(result, error(UNAVAILABLE, "RabbitMQ publish expired before being sent", null));
            return;
        }
        var pending = new Pending(channel.getNextPublishSeqNo(), UUID.randomUUID().toString(),
                new PublishReceipt(message.messageId(), target.exchange(), target.routingKey()), result);
        var headers = new HashMap<String, Object>(message.headers());
        headers.put(PUBLISH_TOKEN, pending.token);
        var properties = new AMQP.BasicProperties.Builder()
                .messageId(message.messageId()).contentType(message.contentType()).headers(headers).deliveryMode(2).build();

        bySequence.put(pending.sequence, pending);
        byToken.put(pending.token, pending);
        pending.timeout = client.schedule(() -> disconnect(new IOException("RabbitMQ publisher confirm timeout")),
                remaining, TimeUnit.NANOSECONDS);
        try {
            channel.basicPublish(target.exchange(), target.routingKey(), true, properties, message.body());
        } catch (IOException | RuntimeException failure) {
            disconnect(failure);
        }
    }

    private void returned(Channel source, Return returned) {
        if (source != channel) {
            return;
        }
        var headers = returned.getProperties().getHeaders();
        Object token = headers == null ? null : headers.get(PUBLISH_TOKEN);
        var pending = token == null ? null : byToken.get(token.toString());
        if (pending != null) {
            // A mandatory return precedes its confirm. Keep the sequence reserved until that confirm.
            pending.returned = error(UNROUTABLE, "RabbitMQ returned publish: " + returned.getReplyText(), null);
        }
    }

    private void confirmed(Channel source, long sequence, boolean multiple, boolean ack) {
        if (source != channel) {
            return;
        }
        if (multiple) {
            var confirmed = sequence == 0 ? bySequence.values() : bySequence.headMap(sequence, true).values();
            for (Pending pending : new ArrayList<>(confirmed)) {
                finish(pending, ack);
            }
        } else {
            var pending = bySequence.get(sequence);
            if (pending != null) {
                finish(pending, ack);
            }
        }
    }

    private void finish(Pending pending, boolean ack) {
        remove(pending);
        if (pending.returned != null) {
            fail(pending.result, pending.returned);
        } else if (ack) {
            capacity.release();
            client.succeed(pending.result, pending.receipt);
        } else {
            fail(pending.result, error(NACKED, "RabbitMQ negatively confirmed publish", null));
        }
    }

    void disconnect(Throwable cause) {
        var previous = channel;
        channel = null;
        for (Pending pending : new ArrayList<>(bySequence.values())) {
            remove(pending);
            fail(pending.result, pending.returned != null ? pending.returned
                    : error(UNKNOWN, "RabbitMQ publish outcome is unknown", cause));
        }
        if (previous != null && !client.isClosing()) {
            RabbitMqClient.abort(previous);
        }
    }

    private void remove(Pending pending) {
        bySequence.remove(pending.sequence);
        byToken.remove(pending.token);
        pending.timeout.cancel(false);
    }

    private void fail(Promise<PublishReceipt> result, RabbitMqPublishException failure) {
        capacity.release();
        client.fail(result, failure);
    }

    private static RabbitMqPublishException error(RabbitMqPublishException.Reason reason, String message, Throwable cause) {
        return new RabbitMqPublishException(reason, message, cause);
    }

    /**
     * Tracks a publish until confirmation, return, or timeout settles it.
     */
    private static final class Pending {
        private final long sequence;
        private final String token;
        private final PublishReceipt receipt;
        private final Promise<PublishReceipt> result;
        private ScheduledFuture<?> timeout;
        private RabbitMqPublishException returned;

        private Pending(long sequence, String token, PublishReceipt receipt, Promise<PublishReceipt> result) {
            this.sequence = sequence;
            this.token = token;
            this.receipt = receipt;
            this.result = result;
        }
    }
}
