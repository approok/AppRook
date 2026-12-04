package com.approok.mqtt;

import java.util.OptionalInt;

/**
 * Reports why an MQTT publish failed. Check {@link #outcome()} before deciding whether to retry an
 * operation that may already have reached the broker.
 */
public final class MqttPublishException extends RuntimeException {
    /**
     * The delivery outcome for the failed publish.
     */
    private final Outcome outcome;
    /**
     * The broker's reason code, when available.
     */
    private final OptionalInt reasonCode;

    MqttPublishException(Outcome outcome, String message, Throwable cause, OptionalInt reasonCode) {
        super(message, cause);
        this.outcome = outcome;
        this.reasonCode = reasonCode;
    }

    /**
     * {@return the delivery outcome for the failed publish}
     */
    public Outcome outcome() {
        return outcome;
    }

    /**
     * {@return the broker's reason code when available}
     */
    public OptionalInt reasonCode() {
        return reasonCode;
    }

    /** UNKNOWN_OUTCOME means the broker may already have accepted the message. */
    public enum Outcome {
        /**
         * The client did not send the publication.
         */
        NOT_SENT,
        /**
         * The broker replied with a publish failure.
         */
        BROKER_REJECTED,
        /**
         * The broker may already have accepted the publication.
         */
        UNKNOWN_OUTCOME
    }
}
