package com.approok.core.log;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.ErrorManager;
import java.util.logging.FileHandler;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;

import com.approok.core.Context;
import com.approok.core.app.AppRookConfig;
import com.approok.core.json.JsonObject;
import com.approok.core.log.audit.AuditLog;
import com.approok.core.type.AuditType;
import com.approok.core.type.LogLevel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileLogOutputFormatTest {
    @Test
    void jsonLinesPreservesStructuredFieldsAndEscapesEmbeddedNewlines(@TempDir Path directory) throws Exception {
        var config = FileLogOutputConfig.of(new JsonObject().put("format", "JSON_LINES")
                .put("localLogFilePath", directory.toString()).put("maximumLocalFileCount", 1));
        assertEquals(FileLogOutputConfig.Format.JSON_LINES, config.getFormat());

        String message = "İçe aktarma başladı\nFatura \"A1\"";
        var event = new Log(LogLevel.DEBUG, message);
        event.setInstant(Instant.ofEpochMilli(1_700_000_000_000L));
        event.setTrackingId("request-1");
        event.setSourceName("invoice-importer");
        var audit = new AuditLog("request-2", new AuditType("Import") {
            @Override protected String createMessage() { return "finished"; }
            @Override public JsonObject toJson() { return new JsonObject().put("invoice", "A1"); }
        });

        try (var output = new FileLogOutputProvider(config)) {
            var logger = Logger.create().addLogOutputProvider(output);
            logger.log(event);
            logger.log(audit);
            output.close();
            assertTrue(output.awaitTermination(5, TimeUnit.SECONDS));
        }

        List<String> lines = Files.readAllLines(singleFile(directory, ".jsonl"), StandardCharsets.UTF_8);
        assertEquals(2, lines.size());
        var first = new JsonObject(lines.get(0));
        assertEquals(message, first.getString("message"));
        assertEquals("DEBUG", first.getString("logLevel"));
        assertEquals(1_700_000_000_000L, first.getLong("timeStamp"));
        assertEquals("request-1", first.getString("trackingId"));
        assertEquals("invoice-importer", first.getString("sourceName"));
        var second = new JsonObject(lines.get(1));
        assertEquals("AUDIT", second.getString("logLevel"));
        assertEquals("A1", second.getJsonObject("data").getString("invoice"));
    }

    @Test
    void appRookLevelFilteringDoesNotLoseRecordsToJulHandlerSettings(@TempDir Path directory) throws Exception {
        var config = new FileLogOutputConfig().setFormat(FileLogOutputConfig.Format.JSON_LINES);
        var file = directory.resolve("levels.jsonl");
        try (var output = new FileLogOutputProvider(config, (settings, jsonLines) -> {
            var handler = new FileHandler(file.toString());
            handler.setLevel(Level.WARNING);
            handler.setFilter(record -> false);
            return handler;
        }, 1)) {
            var write = output.writeLog(new Log(LogLevel.ERROR, "app error"));
            output.close();
            assertTrue(output.awaitTermination(5, TimeUnit.SECONDS));
            assertTrue(write.succeeded());
            assertEquals(0, output.getFailedJsonWriteCount());
        }

        var lines = Files.readAllLines(file);
        assertEquals(1, lines.size());
        var record = new JsonObject(lines.getFirst());
        assertEquals("app error", record.getString("message"));
        assertEquals("ERROR", record.getString("logLevel"));
    }

    @Test
    void xmlRemainsDefaultAndTheJsonHandlerOnlyReceivesItsOwnRecords(@TempDir Path directory) throws Exception {
        var xmlDirectory = Files.createDirectory(directory.resolve("xml"));
        var jsonDirectory = Files.createDirectory(directory.resolve("json"));
        var xmlConfig = new FileLogOutputConfig().setLocalLogFilePath(xmlDirectory.toString())
                .setMaximumLocalFileCount(1);
        var jsonConfig = new FileLogOutputConfig().setLocalLogFilePath(jsonDirectory.toString())
                .setMaximumLocalFileCount(1).setFormat(FileLogOutputConfig.Format.JSON_LINES);
        assertEquals(FileLogOutputConfig.Format.XML, xmlConfig.getFormat());

        var global = java.util.logging.Logger.getGlobal();
        boolean parentHandlers = global.getUseParentHandlers();
        try (var xml = new FileLogOutputProvider(xmlConfig); var json = new FileLogOutputProvider(jsonConfig)) {
            Logger.create().addLogOutputProvider(xml).warn("XML record");
            Logger.create().addLogOutputProvider(json).warn("JSON record");
            json.close();
            assertTrue(json.writeLog(new Log(LogLevel.WARNING, "closed output")).failed());
            assertTrue(json.awaitTermination(5, TimeUnit.SECONDS));
        } finally {
            global.setUseParentHandlers(parentHandlers);
        }

        String xml = Files.readString(singleFile(xmlDirectory, ".log"));
        assertTrue(xml.contains("<message>XML record</message>"));
        assertFalse(xml.contains("JSON record"));
        var json = Files.readAllLines(singleFile(jsonDirectory, ".jsonl"), StandardCharsets.UTF_8);
        assertEquals(1, json.size());
        assertEquals("JSON record", new JsonObject(json.getFirst()).getString("message"));
    }

    @Test
    void aStalledWriterLeavesTheContextRunningAndDrainsOnlyAcceptedRecords() throws Exception {
        var config = new FileLogOutputConfig().setFormat(FileLogOutputConfig.Format.JSON_LINES);
        var writerStarted = new CountDownLatch(1);
        var releaseWriter = new CountDownLatch(1);
        var messages = new ConcurrentLinkedQueue<String>();
        var writerClosed = new CountDownLatch(1);
        var handler = new Handler() {
            @Override public void publish(LogRecord record) {
                writerStarted.countDown();
                try {
                    if (!releaseWriter.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Writer was not released");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
                messages.add(new JsonObject(record.getMessage()).getString("message"));
            }
            @Override public void flush() {}
            @Override public void close() { writerClosed.countDown(); }
        };
        var runtime = AppRookConfig.defaultConfig();
        runtime.setContextThreadCount(1);
        runtime.setWorkerThreadCount(1);
        var context = new Context(runtime) {};
        try (var output = new FileLogOutputProvider(config, (settings, jsonLines) -> handler, 1)) {
            var logger = Logger.create().addLogOutputProvider(output);
            context.runOnContext(ignored -> logger.info("active record"));
            assertTrue(writerStarted.await(3, TimeUnit.SECONDS));

            var queuedRecord = new Log(LogLevel.INFO, "queued record");
            var contextProgress = new CompletableFuture<Void>();
            context.runOnContext(ignored -> {
                logger.log(queuedRecord);
                queuedRecord.setMessage("changed after submission");
                logger.info("overflow record");
                contextProgress.complete(null);
            });
            contextProgress.get(3, TimeUnit.SECONDS);
            assertEquals(1, output.getRejectedJsonLogCount());

            output.close();
            assertFalse(output.awaitTermination(0, TimeUnit.SECONDS));
            releaseWriter.countDown();
            assertTrue(output.awaitTermination(5, TimeUnit.SECONDS));
            assertEquals(0, writerClosed.getCount());
            assertEquals(List.of("active record", "queued record"), List.copyOf(messages));
        } finally {
            releaseWriter.countDown();
            var contextStopped = context.getContextEventLoopGroup().shutdownGracefully(0, 2, TimeUnit.SECONDS);
            var workerStopped = context.getWorkerEventLoopGroup().shutdownGracefully(0, 2, TimeUnit.SECONDS);
            contextStopped.get(5, TimeUnit.SECONDS);
            workerStopped.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aFileHandlerWriteFailureIsVisibleWhenLoggingThroughTheNormalLogger() throws Exception {
        var config = new FileLogOutputConfig().setFormat(FileLogOutputConfig.Format.JSON_LINES);
        var handler = new Handler() {
            @Override public void publish(LogRecord record) {
                reportError("simulated file write error", new IOException("write failed"), ErrorManager.WRITE_FAILURE);
            }
            @Override public void flush() {}
            @Override public void close() {}
        };
        try (var output = new FileLogOutputProvider(config, (settings, jsonLines) -> handler, 1)) {
            Logger.create().addLogOutputProvider(output).error("write failure");
            output.close();
            assertTrue(output.awaitTermination(5, TimeUnit.SECONDS));
            assertEquals(1, output.getFailedJsonWriteCount());
            assertEquals(0, output.getRejectedJsonLogCount());
        }
    }

    private static Path singleFile(Path directory, String extension) throws IOException {
        try (var files = Files.list(directory)) {
            var matches = files.filter(path -> path.getFileName().toString().endsWith(extension)).toList();
            assertEquals(1, matches.size());
            return matches.getFirst();
        }
    }
}
