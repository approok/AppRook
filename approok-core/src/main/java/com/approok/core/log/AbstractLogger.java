package com.approok.core.log;

import com.approok.core.type.LogLevel;
import com.approok.core.telemetry.TraceContext;

import java.util.List;

/** Base implementation providing shared logging behavior. */
public abstract class AbstractLogger implements Logger {

    private List<LogOutputProvider> logOutputProviders;

    /** Creates a logger with default field values. */
    public AbstractLogger() {
    }

    /**
     * Writes the to all providers to the configured destination.
     *
     * @param level level for this operation
     * @param message message text
     * @param trackingId identifier used to correlate related records
     * @return the write to all providers result
     */
    public Log writeToAllProviders(LogLevel level, String message, String trackingId) {
        Log log = new Log(level, message);

        if (trackingId != null)
            log.setTrackingId(trackingId);

        return log(log);
    }

    @Override
    public Log log(Log log) {
        String traceparent = TraceContext.current();
        if (traceparent != null && log.getTraceparent() == null) {
            log.setTraceparent(traceparent);
        }
        for (LogOutputProvider logOutputProvider : logOutputProviders) {
            logOutputProvider.writeLog(log);
        }
        return log;
    }

    @Override
    public List<LogOutputProvider> logOutputProviders() {
        return logOutputProviders;
    }

    @Override
    public void logOutputProviders(List<LogOutputProvider> logOutputProviders) {
        this.logOutputProviders = logOutputProviders;
    }

}
