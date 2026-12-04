package com.approok.log;

import java.time.Instant;

import com.approok.core.type.LogLevel;

/** A detached log record prepared for an external destination. */
public final class LogExportRecord {
    private final Instant time;
    private final LogLevel level;
    private final String traceparent;
    private final String serviceName;
    private String message;

    LogExportRecord(Instant time, LogLevel level, String message, String traceparent, String serviceName) {
        this.time = time;
        this.level = level;
        this.message = message;
        this.traceparent = traceparent;
        this.serviceName = serviceName;
    }

    String serviceName() {
        return serviceName;
    }

    /** {@return the time of the original log} */
    public Instant time() {
        return time;
    }

    /** {@return the severity of the original log} */
    public LogLevel level() {
        return level;
    }

    /** {@return the original trace context, if present} */
    public String traceparent() {
        return traceparent;
    }

    /** {@return the outbound message, or null if absent or longer than 4096 characters} */
    public String message() {
        return message;
    }

    /**
     * Replaces the outbound message. The exporter's approved message policy is applied to the replacement.
     * @param message new message, or null to export metadata only
     */
    public void setMessage(String message) {
        this.message = message;
    }
}
