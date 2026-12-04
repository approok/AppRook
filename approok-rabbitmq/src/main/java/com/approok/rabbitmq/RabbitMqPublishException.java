package com.approok.rabbitmq;

/** Outcome of an unsuccessful publish attempt. UNKNOWN may already exist at the broker. */
public final class RabbitMqPublishException extends RuntimeException {
    /**
     * Describes why a publish failed and whether the broker may already have handled it.
     */
    public enum Reason {
        /**
         * The client was not ready to publish.
         */
        UNAVAILABLE,
        /**
         * The client reached its pending confirmation limit.
         */
        OVERLOADED,
        /**
         * The broker returned the message because it could not route it.
         */
        UNROUTABLE,
        /**
         * The broker negatively acknowledged the publish.
         */
        NACKED,
        /**
         * The final outcome could not be determined. The broker may already have received the
         * publish.
         */
        UNKNOWN
    }

    /**
     * The reason the publish failed.
     */
    private final Reason reason;

    RabbitMqPublishException(Reason reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = reason;
    }

    /**
     * {@return the reason this publish failed}
     */
    public Reason reason() {
        return reason;
    }
}
