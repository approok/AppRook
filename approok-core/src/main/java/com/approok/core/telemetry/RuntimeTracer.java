package com.approok.core.telemetry;

/**
 * Connects AppRook's runtime operations to a tracing backend. Implement this
 * interface to control how spans are recorded and exported, and install the
 * adapter with {@link com.approok.core.Context#tracer(RuntimeTracer)}.
 * Keep span callbacks brief because callers use them on the operation's path.
 */
public interface RuntimeTracer {
    /**
     * Identifies the runtime entry point so the tracing adapter can label its spans.
     */
    enum Kind {
        /**
         * An operation handled by the HTTP gateway.
         */
        GATEWAY,
        /**
         * An operation handled by an application HTTP listener.
         */
        HTTP_SERVER,
        /**
         * An event bus operation.
         */
        EVENT_BUS
    }

    /**
     * Starts a span for the given operation. Return {@code null} to skip recording
     * that span.
     *
     * @param kind the runtime entry point that started the operation
     * @param operation the name supplied by the runtime
     * @param parent the W3C traceparent header, or {@code null} for a root span
     * @return the new span, or {@code null} to skip it
     */
    Span start(Kind kind, String operation, String parent);

    /**
     * Releases tracing and export resources. An adapter with asynchronous shutdown
     * should run the callback once its shutdown finishes. The default implementation
     * calls it immediately.
     *
     * @param whenStopped the callback to run once shutdown completes
     */
    default void stop(Runnable whenStopped) {
        whenStopped.run();
    }

    /**
     * Represents one operation and the trace header it passes to downstream work.
     * Return your own implementation from
     * {@link RuntimeTracer#start(RuntimeTracer.Kind, String, String)} to supply
     * that header and record the final outcome.
     */
    interface Span {
        /** {@return the W3C header representing this span} */
        String traceparent();

        /**
         * Finishes the span and records the operation's outcome.
         *
         * @param failed whether the operation failed
         */
        void end(boolean failed);
    }
}
