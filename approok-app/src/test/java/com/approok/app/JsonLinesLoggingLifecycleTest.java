package com.approok.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.BindException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import com.approok.core.app.WiApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.log.FileLogOutputProvider;
import com.approok.core.log.Log;
import com.approok.core.type.LogLevel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JsonLinesLoggingLifecycleTest {
    @Test
    void configuredNormalAndAuditFilesAreClosedBeforeTheStopCallback(@TempDir Path directory) throws Exception {
        var regular = Files.createDirectory(directory.resolve("regular"));
        var audit = Files.createDirectory(directory.resolve("audit"));
        var application = configuredApp(directory, regular, audit, new JsonObject().put("type", "EventBusApp"));
        application.getApplicationInitializer().init();
        var runtime = application.deployed.get(10, TimeUnit.SECONDS);
        var regularOutput = (FileLogOutputProvider) runtime.logger().logOutputProviders().getFirst();
        var auditOutput = (FileLogOutputProvider) runtime.logger().auditLogger().logOutputProviders().getFirst();
        try {
            var expected = IntStream.range(0, 128).mapToObj(index -> "queued-test-record-" + index).toList();
            var stopped = new CompletableFuture<Void>();
            runtime.runOnContext(ignored -> {
                expected.forEach(runtime.logger()::info);
                runtime.logger().auditLogger().info("audit-before-stop");
                application.stop(result -> {
                    try {
                        assertTrue(result.succeeded(), () -> String.valueOf(result.cause()));
                        assertEquals(expected, messages(regular).stream()
                                .filter(message -> message.startsWith("queued-test-record-")).toList());
                        assertEquals(List.of("audit-before-stop"), messages(audit));
                        assertTrue(regularOutput.writeLog(new Log(LogLevel.INFO, "after stop")).failed());
                        assertTrue(auditOutput.writeLog(new Log(LogLevel.INFO, "after stop")).failed());
                        stopped.complete(null);
                    } catch (Throwable failure) {
                        stopped.completeExceptionally(failure);
                    }
                });
            });
            stopped.get(10, TimeUnit.SECONDS);
        } finally {
            regularOutput.close();
            auditOutput.close();
            stopEventLoops(runtime);
        }
    }

    @Test
    void deployedHookFailureKeepsTheRunningApplicationsJsonOutputOpen(@TempDir Path directory) throws Exception {
        var regular = Files.createDirectory(directory.resolve("regular"));
        var audit = Files.createDirectory(directory.resolve("audit"));
        var application = configuredApp(directory, regular, audit, new JsonObject().put("type", "EventBusApp"));
        application.deployedHook = runtime -> {
            throw new IllegalStateException("test deployed hook failure");
        };
        application.getApplicationInitializer().init();
        var runtime = application.deployed.get(10, TimeUnit.SECONDS);
        try {
            runtime.logger().info("record after deployed hook");
            var stopped = new CompletableFuture<AsyncResult<Void>>();
            application.stop(stopped::complete);
            assertTrue(stopped.get(10, TimeUnit.SECONDS).succeeded());
            assertEquals(1, application.deployedCallbacks.get());
            assertEquals(0, application.failedCallbacks.get());
            assertTrue(messages(regular).contains("test deployed hook failure"));
            assertTrue(messages(regular).contains("record after deployed hook"));
        } finally {
            stopEventLoops(runtime);
        }
    }

    @Test
    void buildValidationFailureClosesConfiguredFilesBeforeReportingTheOriginalError(@TempDir Path directory)
            throws Exception {
        var regular = Files.createDirectory(directory.resolve("regular"));
        var audit = Files.createDirectory(directory.resolve("audit"));
        var application = configuredApp(directory, regular, audit, new JsonObject().put("type", "RestAPIApp"));

        application.getApplicationInitializer().init();

        var failure = application.startupFailure.get(10, TimeUnit.SECONDS);
        assertInstanceOf(NullPointerException.class, failure);
        assertTrue(failure.getMessage().contains("endPointconfiguration"));
        assertNull(application.getApplication());
        assertEquals(1, application.failedCallbacks.get());
    }

    @Test
    void deploymentBindFailureClosesTransferredFilesBeforeReportingTheOriginalError(@TempDir Path directory)
            throws Exception {
        var regular = Files.createDirectory(directory.resolve("regular"));
        var audit = Files.createDirectory(directory.resolve("audit"));
        try (var occupied = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))) {
            var application = configuredApp(directory, regular, audit, new JsonObject().put("type", "RestAPIApp")
                    .put("endPointConfig", new JsonObject().put("host", "127.0.0.1")
                            .put("port", occupied.getLocalPort()).put("rootPath", "/")));
            application.getApplicationInitializer().init();
            try {
                assertInstanceOf(BindException.class, application.startupFailure.get(10, TimeUnit.SECONDS));
                assertNotNull(application.getApplication());
                assertEquals(1, application.failedCallbacks.get());
            } finally {
                if (application.getApplication() != null) stopEventLoops(application.getApplication());
            }
        }
    }

    private static RecordingApplication configuredApp(Path directory, Path regular, Path audit, JsonObject config)
            throws IOException {
        var configFile = directory.resolve("app.json");
        Files.writeString(configFile, config.put("name", "json-lines-lifecycle-test")
                .put("eventBusConfig", new JsonObject())
                .put("appRookConfig", new JsonObject().put("contextThreadCount", 1).put("workerThreadCount", 1))
                .put("logger", new JsonObject().put("providers", fileOutput(regular))
                        .put("audit", new JsonObject().put("providers", fileOutput(audit))))
                .encode());
        return new RecordingApplication(configFile, regular, audit);
    }

    private static void stopEventLoops(WiApplication runtime) throws Exception {
        var contextStopped = runtime.getContextEventLoopGroup().shutdownGracefully(0, 2, TimeUnit.SECONDS);
        var workerStopped = runtime.getWorkerEventLoopGroup().shutdownGracefully(0, 2, TimeUnit.SECONDS);
        contextStopped.get(5, TimeUnit.SECONDS);
        workerStopped.get(5, TimeUnit.SECONDS);
    }

    private static JsonArray fileOutput(Path directory) {
        return new JsonArray().add(new JsonObject().put("type", "FILE").put("format", "JSON_LINES")
                .put("localLogFilePath", directory.toString()).put("maximumLocalFileCount", 1));
    }

    private static List<String> messages(Path directory) throws IOException {
        try (var current = Files.list(directory)) {
            var files = current.toList();
            assertEquals(1, files.size());
            assertTrue(files.getFirst().getFileName().toString().endsWith(".jsonl"));
            return Files.readAllLines(files.getFirst()).stream()
                    .map(line -> new JsonObject(line).getString("message")).toList();
        }
    }

    private static final class RecordingApplication extends AbstractApplication {
        private final CompletableFuture<WiApplication> deployed = new CompletableFuture<>();
        private final CompletableFuture<Throwable> startupFailure = new CompletableFuture<>();
        private final AtomicInteger deployedCallbacks = new AtomicInteger();
        private final AtomicInteger failedCallbacks = new AtomicInteger();
        private final ApplicationInitializer initializer;
        private final List<Path> logDirectories;
        private Consumer<WiApplication> deployedHook = runtime -> {};

        private RecordingApplication(Path file, Path regular, Path audit) {
            initializer = new ApplicationInitializer(new String[] {"-c", "--f", file.toString()}, this);
            logDirectories = List.of(regular, audit);
        }

        @Override
        public ApplicationInitializer getApplicationInitializer() {
            return initializer;
        }

        @Override
        public void deployed(WiApplication application) {
            deployedCallbacks.incrementAndGet();
            try {
                deployedHook.accept(application);
            } finally {
                deployed.complete(application);
            }
        }

        @Override
        public void onBuildException(Throwable failure) {
            failedCallbacks.incrementAndGet();
            try {
                // Checking inside the error callback proves file locks were released before failure was reported.
                for (var directory : logDirectories) messages(directory);
                startupFailure.complete(failure);
            } catch (Throwable lockFailure) {
                startupFailure.completeExceptionally(lockFailure);
            }
            deployed.completeExceptionally(failure);
        }

        @Override
        public void stop(Handler<AsyncResult<Void>> handler) {
            getApplication().stopApplication(handler);
        }
    }
}
