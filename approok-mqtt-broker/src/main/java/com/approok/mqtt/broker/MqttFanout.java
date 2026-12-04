package com.approok.mqtt.broker;

import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import io.netty.buffer.ByteBufUtil;
import io.netty.channel.EventLoop;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.concurrent.ScheduledFuture;
import io.netty.handler.codec.mqtt.MqttPublishMessage;

/** FIFO fan-out on the broker event loop. QoS 1 ownership completes after all recipients are processed. */
final class MqttFanout {
    private static final int RECIPIENTS_PER_TURN = 32;
    private final EventExecutor loop;
    private final MqttBrokerConfig.Limits limits;
    private final ArrayDeque<Publication> jobs = new ArrayDeque<>();
    private long pendingBytes;
    private boolean scheduled;
    private boolean closed;
    private ScheduledFuture<?> continuation;
    private volatile long dropped;

    /**
     * Represents a session that can receive a matched publication.
     */
    interface Subscriber {
        boolean deliver(Publication publication);
    }

    /** The byte array is created on the first QoS 1 delivery and shared read-only by its recipients. */
    static final class Publication {
        final MqttPublishMessage message;
        final int wireBytes;
        private final List<? extends Subscriber> recipients;
        private final Consumer<Boolean> completion;
        private byte[] payload;
        private boolean accepted = true;
        private int next;

        private Publication(MqttPublishMessage message, int wireBytes, List<? extends Subscriber> recipients,
                            Consumer<Boolean> completion) {
            this.message = message.retainedDuplicate();
            this.wireBytes = wireBytes;
            this.recipients = recipients;
            this.completion = completion;
        }

        byte[] payload() {
            if (payload == null) {
                var buffer = message.payload();
                payload = ByteBufUtil.getBytes(buffer, buffer.readerIndex(), buffer.readableBytes(), true);
            }
            return payload;
        }
    }

    MqttFanout(EventExecutor loop, MqttBrokerConfig.Limits limits) {
        this.loop = loop;
        this.limits = limits;
    }

    /** The caller owns the inbound message and supplies an immutable snapshot of subscribers. */
    void offer(MqttPublishMessage message, int wireBytes, List<? extends Subscriber> recipients) {
        offer(message, wireBytes, recipients, null);
    }

    void offer(MqttPublishMessage message, int wireBytes, List<? extends Subscriber> recipients,
               Consumer<Boolean> completion) {
        if (recipients.isEmpty() && completion == null) return;
        // Even a QoS 1 publication with no recipient must ACK in arrival order.
        long work = (long) wireBytes * Math.max(1, recipients.size());
        if (closed || jobs.size() == limits.maxPendingFanoutJobs() || work > limits.maxPendingFanoutBytes() - pendingBytes) {
            if (completion == null) dropped++;
            else completion.accept(false);
            return;
        }
        jobs.addLast(new Publication(message, wireBytes, recipients, completion));
        pendingBytes += work;
        if (!scheduled) {
            scheduled = true;
            schedule(false);
        }
    }

    private void schedule(boolean continuing) {
        try {
            // A delayed continuation lets the network loop poll sockets again before another slice.
            if (continuing && loop instanceof EventLoop)
                continuation = loop.schedule(this::drain, 1, TimeUnit.MILLISECONDS);
            else loop.execute(this::drain);
        } catch (RejectedExecutionException stopping) {
            close();
        }
    }

    private void drain() {
        continuation = null;
        try {
            deliverSlice();
        } finally {
            if (jobs.isEmpty()) scheduled = false;
            else schedule(true);
        }
    }

    private void deliverSlice() {
        int recipients = 0;
        long bytes = 0;
        // One maximum-size packet always fits. Each turn also has a cap for tiny packets.
        while (!jobs.isEmpty() && recipients < RECIPIENTS_PER_TURN) {
            var publication = jobs.getFirst();
            if (bytes + publication.wireBytes > limits.maxPacketBytes()) break;
            bytes += publication.wireBytes;
            recipients++;
            pendingBytes -= publication.wireBytes;
            try {
                if (!publication.recipients.isEmpty() && !publication.recipients.get(publication.next++).deliver(publication))
                    publication.accepted = false;
            } catch (RuntimeException failure) {
                publication.accepted = false;
                System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING, "MQTT fan-out delivery failed", failure);
            } finally {
                if (publication.next == publication.recipients.size()) {
                    jobs.removeFirst().message.release();
                    if (publication.completion != null) publication.completion.accept(publication.accepted);
                }
            }
        }
    }

    long droppedPublications() { return dropped; }

    void close() {
        closed = true;
        if (continuation != null) continuation.cancel(false);
        while (!jobs.isEmpty()) jobs.removeFirst().message.release();
        pendingBytes = 0;
    }
}
