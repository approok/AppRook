package com.approok.core.telemetry;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Carries the current W3C trace header across AppRook callbacks.
 * Use {@link #enter(String)} in a try-with-resources block for work on the
 * current thread, or {@link #wrap(Runnable)} to carry the header to an executor.
 */
public final class TraceContext {
    /**
     * The HTTP header name used for W3C trace context.
     */
    public static final String HEADER = "traceparent";
    private static final Pattern VERSION_ZERO = Pattern.compile("00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}");
    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();
    private static final Scope UNCHANGED = () -> {};

    private TraceContext() {}

    /**
     * {@return the supported, valid traceparent, or null}
     *
     * @param header the W3C traceparent header to check, possibly {@code null}
     */
    public static String normalize(String header) {
        return header != null && header.length() == 55 && VERSION_ZERO.matcher(header).matches()
                && !header.regionMatches(3, "00000000000000000000000000000000", 0, 32)
                && !header.regionMatches(36, "0000000000000000", 0, 16) ? header : null;
    }

    /** {@return the active traceparent for this callback, or null} */
    public static String current() {
        return CURRENT.get();
    }

    /**
     * Binds a trace header to the current thread until the returned scope closes.
     * Close nested scopes in reverse order to restore the previous header.
     *
     * @param traceparent the header to bind, or {@code null} to clear it for this scope
     * @return the scope to close on the same thread
     */
    public static Scope enter(String traceparent) {
        String previous = current();
        if (Objects.equals(previous, traceparent)) return UNCHANGED;
        set(traceparent);
        return () -> set(previous);
    }

    /**
     * Captures the current trace header for a task submitted to an executor.
     *
     * @param task the work to run under the captured header
     * @return a wrapped task, or the original task if no header is active
     */
    public static Runnable wrap(Runnable task) {
        String traceparent = current();
        if (traceparent == null) return task;
        return () -> {
            try (var scope = enter(traceparent)) {
                task.run();
            }
        };
    }

    private static void set(String traceparent) {
        if (traceparent == null) CURRENT.remove();
        else CURRENT.set(traceparent);
    }

    /**
     * Restores the previous thread-local trace header when closed. Obtain a scope
     * from {@link TraceContext#enter(String)} and close it on the same thread.
     */
    @FunctionalInterface
    public interface Scope extends AutoCloseable {
        /**
         * Restores the trace header that was active before this scope opened.
         */
        @Override
        void close();
    }
}
