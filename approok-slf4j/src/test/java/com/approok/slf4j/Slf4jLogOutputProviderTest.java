package com.approok.slf4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import com.approok.core.log.Logger;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.logging.LoggingHandler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

@ResourceLock(Resources.SYSTEM_ERR)
class Slf4jLogOutputProviderTest {
    @Test
    void appRookAndLibraryMessagesReachTheSameSlf4jBackendWithTheirLevels() throws Exception {
        var captured = new ByteArrayOutputStream();
        PrintStream previous = System.err;
        try (var sink = new PrintStream(captured, true, StandardCharsets.UTF_8)) {
            System.setErr(sink);
            try (var output = new Slf4jLogOutputProvider("approok-test")) {
                Logger.create().addLogOutputProvider(output).warn("AppRook record");
                var channel = new EmbeddedChannel(new LoggingHandler("library-test",
                        io.netty.handler.logging.LogLevel.ERROR));
                try {
                    channel.writeInbound("Netty record");
                } finally {
                    channel.finishAndReleaseAll();
                }
                output.close();
                assertTrue(output.awaitTermination(5, TimeUnit.SECONDS));
            }
        } finally {
            System.setErr(previous);
        }

        String contents = captured.toString(StandardCharsets.UTF_8);
        assertTrue(contents.lines().anyMatch(line -> line.contains("WARN approok-test")
                && line.contains("AppRook record") && line.startsWith("[approok-slf4j")), contents);
        assertTrue(contents.lines().anyMatch(line -> line.contains("ERROR library-test")
                && line.contains("Netty record")), contents);
    }

    @Test
    void aStalledBackendFillsOnlyTheBoundedQueueAndCloseDrainsAcceptedRecords() throws Exception {
        var backendCalled = new CountDownLatch(1);
        var unblockBackend = new CountDownLatch(1);
        var captured = new ByteArrayOutputStream();
        PrintStream previous = System.err;
        try (var sink = new PrintStream(new OutputStream() {
            @Override public void write(int value) throws IOException {
                backendCalled.countDown();
                try {
                    if (!unblockBackend.await(5, TimeUnit.SECONDS)) throw new IOException("Backend was not released");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException(interrupted);
                }
                captured.write(value);
            }
        }, true, StandardCharsets.UTF_8)) {
            System.setErr(sink);
            try (var output = new Slf4jLogOutputProvider("slow-backend", 1)) {
                var logger = Logger.create().addLogOutputProvider(output);
                logger.info("active record");
                assertTrue(backendCalled.await(3, TimeUnit.SECONDS));

                logger.info("waiting record");
                assertEquals(0, output.getRejectedLogCount());
                logger.info("overflow record");
                assertEquals(1, output.getRejectedLogCount());

                output.close();
                assertFalse(output.awaitTermination(0, TimeUnit.SECONDS));
                logger.info("after close");
                assertEquals(2, output.getRejectedLogCount());
                unblockBackend.countDown();
                assertTrue(output.awaitTermination(5, TimeUnit.SECONDS));
            } finally {
                unblockBackend.countDown();
            }
        } finally {
            System.setErr(previous);
        }

        String contents = captured.toString(StandardCharsets.UTF_8);
        assertTrue(contents.contains("active record"), contents);
        assertTrue(contents.contains("waiting record"), contents);
        assertFalse(contents.contains("overflow record"), contents);
        assertFalse(contents.contains("after close"), contents);
    }
}
