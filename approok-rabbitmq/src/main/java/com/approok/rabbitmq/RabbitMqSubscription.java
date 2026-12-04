package com.approok.rabbitmq;

import com.approok.core.async.Future;

/** An active subscription. Cancelling it stops deliveries and drains already-running handlers. */
public interface RabbitMqSubscription {
    /**
     * {@return the name used to register this consumer}
     */
    String name();

    /**
     * Stops broker deliveries for this subscription and drains running handlers.
     *
     * @return the future for subscription cancellation
     */
    Future<Void> cancel();

    /**
     * Completes on cancellation or reports why the broker subscription stopped.
     *
     * @return the future that reports the end of this subscription
     */
    Future<Void> completion();
}
