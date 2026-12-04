package com.approok.slf4j;

import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;

import com.approok.core.async.Future;
import com.approok.core.async.Promise;
import com.approok.core.log.Log;
import com.approok.core.log.LogOutputConfig;
import com.approok.core.log.LogOutputProvider;
import com.approok.core.type.LogLevel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;

/**
 * Sends AppRook records to the application's SLF4J 2 backend. Register it with
 * {@code application.logger().addLogOutputProvider(output)}. Backend calls run on one
 * worker and a full queue rejects new records. At runtime shutdown, call {@link #close()}
 * and then {@link #awaitTermination(long, TimeUnit)} from a shutdown thread before
 * exiting the JVM.
 */
public final class Slf4jLogOutputProvider implements LogOutputProvider, AutoCloseable {
    private static final int DEFAULT_CAPACITY = 1_024;

    private final Logger backend;
    private final ThreadPoolExecutor worker;
    private final LongAdder rejectedLogs = new LongAdder();
    private volatile LogOutputConfig config = new Slf4jLogOutputConfig();

    /**
     * Creates an output with the default pending capacity.
     *
     * @param loggerName the name of the logger that emitted the record
     */
    public Slf4jLogOutputProvider(String loggerName) {
        this(loggerName, DEFAULT_CAPACITY);
    }

    /**
     * Creates an output for the named SLF4J logger.
     * @param loggerName category in the application's SLF4J backend
     * @param capacity maximum number of pending records, excluding the active write
     */
    public Slf4jLogOutputProvider(String loggerName, int capacity) {
        backend = LoggerFactory.getLogger(Objects.requireNonNull(loggerName, "loggerName"));
        worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(capacity),
                Thread.ofPlatform().daemon().name("approok-slf4j", 0).factory(), (task, executor) -> {
                    rejectedLogs.increment();
                    throw new RejectedExecutionException("SLF4J output is closed or its queue is full");
                });
    }

    @Override
    public Future<Void> writeLog(Log log) {
        var completion = Promise.<Void>promise();
        try {
            if (!canBeWritten(log)) {
                completion.complete();
                return completion.future();
            }
            var entry = new Entry(log.getLogLevel(), log.getMessage(), log.getTrackingId(), log.getThrown(),
                    config.consolePrintEnabled() ? log.toString() : null);
            worker.execute(() -> write(entry, completion));
        } catch (RuntimeException failure) {
            completion.tryFail(failure);
        }
        return completion.future();
    }

    private void write(Entry entry, Promise<Void> completion) {
        try {
            var event = backend.atLevel(slf4jLevel(entry.level())).addKeyValue("approok.level", entry.level().name());
            if (entry.trackingId() != null) {
                event.addKeyValue("approok.tracking_id", entry.trackingId());
            }
            if (entry.cause() != null) {
                event.setCause(entry.cause());
            }
            event.log(entry.message());
            if (entry.consoleText() != null) {
                System.out.println(entry.consoleText());
            }
            completion.tryComplete();
        } catch (RuntimeException failure) {
            completion.tryFail(failure);
        }
    }

    private static Level slf4jLevel(LogLevel level) {
        return switch (level) {
            case TRACE -> Level.TRACE;
            case DEBUG -> Level.DEBUG;
            case WARNING -> Level.WARN;
            case ERROR -> Level.ERROR;
            case INFO, USER, SYSTEM, AUDIT -> Level.INFO;
        };
    }

    @Override
    public LogOutputConfig config() {
        return config;
    }

    @Override
    public Slf4jLogOutputProvider config(LogOutputConfig config) {
        this.config = Objects.requireNonNull(config, "config");
        return this;
    }

    /** {@return the number of eligible records rejected because the queue was full or closed} */
    public long getRejectedLogCount() {
        return rejectedLogs.sum();
    }

    /** Initiates queue draining and returns without waiting for the worker. */
    @Override
    public void close() {
        worker.shutdown();
    }

    /**
     * Waits for the worker and queued backend calls to finish after {@link #close()}.
     * Call from outside an application event loop.
     * @param timeout maximum wait
     * @param unit unit of the timeout
     * @return whether the worker terminated before the deadline
     * @throws InterruptedException if the caller was interrupted
     */
    public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
        return worker.awaitTermination(timeout, unit);
    }

    /**
     * Copies the record fields needed to forward a log to SLF4J.
     */
    private record Entry(LogLevel level, String message, String trackingId, Throwable cause, String consoleText) {}
}
