package com.approok.core.type;

import java.util.Arrays;
import java.util.List;
import java.util.logging.Level;

/** Severity values attached to log entries. */
public enum LogLevel {

    /** Informational application event. */
    INFO,
    /** Recoverable or unexpected application condition. */
    WARNING,
    /** Application error or failed operation. */
    ERROR,
    /** User-related application event. */
    USER,
    /** Debug-level diagnostic event. */
    DEBUG,
    /** Detailed trace event. */
    TRACE,
    /** Runtime system event. */
    SYSTEM,
    /** Structured audit event. */
    AUDIT;

    /**
     * Maps this severity to the level used by Java logging.
     * @return the Java logging level, which can be shared by several severities
     */
    public Level getJavaLogLevel() {
        return switch (this) {
            case INFO, DEBUG, AUDIT -> Level.INFO;
            case ERROR -> Level.SEVERE;
            case SYSTEM -> Level.ALL;
            case WARNING -> Level.WARNING;
            default -> Level.FINE; // TRACE, USER etc
        };
    }

    /**
     * Resolves a label after uppercasing it with the JVM's default locale.
     * @param value case-insensitive severity label
     * @return the matching AppRook severity
     * @throws IllegalArgumentException if the label is unrecognized
     * @throws NullPointerException if the label is null
     */
    public static LogLevel of(String value) {
        return LogLevel.valueOf(value.toUpperCase());
    }

    /** {@return a fixed-size list of the levels in declaration order} */
    public static List<LogLevel> getAll() {
        return Arrays.asList(LogLevel.values());
    }

}
