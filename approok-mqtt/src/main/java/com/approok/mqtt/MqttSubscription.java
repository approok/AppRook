package com.approok.mqtt;

import java.util.function.Supplier;

import com.approok.core.async.Future;

/**
 * Represents an active registration with one MQTT client. Retain it to observe
 * {@link #completion()} or to stop this subscription with {@link #cancel()} .
 */
public final class MqttSubscription {
    private final String alias;
    private final Future<Void> completion;
    private final Supplier<Future<Void>> cancel;

    MqttSubscription(String alias, Future<Void> completion, Supplier<Future<Void>> cancel) {
        this.alias = alias;
        this.completion = completion;
        this.cancel = cancel;
    }

    /**
     * {@return the alias used to subscribe}
     */
    public String alias() {
        return alias;
    }

    /**
     * Settles on cancellation, client shutdown or a terminal subscription failure.
     *
     * @return the future that reports the end of this subscription
     */
    public Future<Void> completion() {
        return completion;
    }

    /**
     * Unsubscribes from the broker. An active subscription closes when the
     * broker acknowledges the request. A request may fail while disconnected
     * or while another subscription operation is in progress.
     *
     * @return the unsubscribe outcome, or success if the registration has already ended
     */
    public Future<Void> cancel() {
        return cancel.get();
    }
}
