package com.approok.examples.log;

import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;

import com.approok.core.log.Logger;
import com.approok.slf4j.Slf4jLogOutputProvider;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.logging.LogLevel;
import io.netty.handler.logging.LoggingHandler;
import io.netty.util.internal.logging.InternalLoggerFactory;
import io.netty.util.internal.logging.Slf4JLoggerFactory;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.config.Property;

/**
 * Sends an AppRook warning and a Netty channel read through SLF4J and verifies
 * the logger name, level and message of both events at one Log4j 2 appender.
 */
public final class Slf4jLoggingExample {

    private static final String APP_MESSAGE = "AppRook skipped a duplicate invoice";
    private static final String LIBRARY_PAYLOAD = "invoice-42";

    private Slf4jLoggingExample() {
    }

    /**
     * Uses a temporary logger namespace to capture backend events, then drains the AppRook
     * output worker and verifies the captured records.
     *
     * @param args unused command-line arguments
     * @throws InterruptedException if the launcher is interrupted while waiting for the worker
     * @throws IllegalStateException if the logging paths or captured records differ from those expected
     */
    public static void main(String[] args) throws InterruptedException {
        if (!(LogManager.getContext(false) instanceof LoggerContext backend)) {
            throw new IllegalStateException("Use the Log4j 2 backend packaged with the examples");
        }
        if (!(InternalLoggerFactory.getDefaultFactory() instanceof Slf4JLoggerFactory)) {
            throw new IllegalStateException("Netty must use SLF4J for this lesson");
        }

        String namespace = "com.approok.examples.slf4j." + UUID.randomUUID();
        String appLogger = namespace + ".approok";
        String libraryLogger = namespace + ".netty";
        var capture = new CaptureAppender();
        var config = backend.getConfiguration();
        var lessonLoggers = new LoggerConfig(namespace, Level.WARN, false);
        capture.start();
        try {
            lessonLoggers.addAppender(capture, null, null);
            config.addLogger(namespace, lessonLoggers);
            backend.updateLoggers();

            emitLogs(appLogger, libraryLogger);
            var appEvent = capture.requireEvent(appLogger, Level.WARN, APP_MESSAGE);
            var libraryEvent = capture.requireEvent(libraryLogger, Level.ERROR, "READ: " + LIBRARY_PAYLOAD);
            System.out.println("AppRook " + appEvent.getLevel() + " " + appEvent.getMessage().getFormattedMessage());
            System.out.println("Netty " + libraryEvent.getLevel() + " " + libraryEvent.getMessage().getFormattedMessage());
            System.out.println("Shared SLF4J backend verified in one Log4j 2 appender.");
        } finally {
            config.removeLogger(namespace);
            backend.updateLoggers();
            capture.stop();
        }
    }

    private static void emitLogs(String appLogger, String libraryLogger) throws InterruptedException {
        var output = new Slf4jLogOutputProvider(appLogger);
        try (output) {
            Logger.create().addLogOutputProvider(output).warn(APP_MESSAGE);
            var channel = new EmbeddedChannel(new LoggingHandler(libraryLogger, LogLevel.ERROR));
            try {
                channel.writeInbound(LIBRARY_PAYLOAD);
            } finally {
                channel.finishAndReleaseAll();
            }
        } finally {
            if (!output.awaitTermination(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("AppRook's SLF4J output worker did not drain");
            }
        }
    }

    private static final class CaptureAppender extends AbstractAppender {
        private final ConcurrentLinkedQueue<LogEvent> events = new ConcurrentLinkedQueue<>();

        private CaptureAppender() {
            super("shared-slf4j-capture", null, null, true, Property.EMPTY_ARRAY);
        }

        @Override
        public void append(LogEvent event) {
            events.add(event.toImmutable());
        }

        private LogEvent requireEvent(String logger, Level level, String messageSuffix) {
            var matching = events.stream()
                    .filter(event -> logger.equals(event.getLoggerName()) && level.equals(event.getLevel()))
                    .filter(event -> event.getMessage().getFormattedMessage().endsWith(messageSuffix))
                    .toList();
            if (matching.size() != 1) {
                throw new IllegalStateException("Expected one " + level + " event from " + logger
                        + " ending with " + messageSuffix + ", found " + matching.size());
            }
            return matching.getFirst();
        }
    }
}
