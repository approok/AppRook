package com.approok.app;

import com.approok.core.app.AppRookConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.SecurityProfile;
import com.approok.core.app.WiApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonObject;
import com.approok.core.telemetry.RuntimeTracer;
import com.approok.observability.OpenTelemetryTracingProvider;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeploymentSecurityProfileIntegrationTest {
    @Test
    void exposesPublicStaticProfileReadAndRejectsAnUnstartedApplication() throws Exception {
        var reader = requiredProfileReader();
        assertTrue(Modifier.isStatic(reader.getModifiers()));
        assertSame(SecurityProfile.class, reader.getReturnType());

        try (var runtime = new RuntimeProbe("unstarted", settings(SecurityProfile.DEVELOPMENT))) {
            var beforeStart = assertThrows(IllegalStateException.class, () -> readProfile(reader, runtime));
            assertNotNull(beforeStart.getMessage());
            String reason = beforeStart.getMessage().toLowerCase(Locale.ROOT);
            assertTrue(reason.contains("profile") && (reason.contains("deploy") || reason.contains("select")),
                    beforeStart.getMessage());
        }
    }

    @Test
    void separateApplicationsKeepTheirSelectedProfilesAfterLiveChangesAndReplacement() throws Exception {
        var reader = requiredProfileReader();
        var development = settings(SecurityProfile.DEVELOPMENT);
        var defaultSelection = settings(null);

        try (var first = new RuntimeProbe("development", development);
                var second = new RuntimeProbe("default-profile", defaultSelection)) {
            deployDirectly(first);
            deployDirectly(second);
            assertSame(development, first.getAppRookConfig());
            assertSame(defaultSelection, second.getAppRookConfig());
            assertSame(SecurityProfile.DEVELOPMENT, readProfile(reader, first));
            assertSame(SecurityProfile.PRODUCTION, readProfile(reader, second));

            development.setSecurityProfile(SecurityProfile.LEGACY);
            assertSame(SecurityProfile.LEGACY, first.getAppRookConfig().getSecurityProfile());
            assertSame(SecurityProfile.DEVELOPMENT, readProfile(reader, first));

            var replacement = settings(SecurityProfile.PRODUCTION);
            first.setAppRookConfig(replacement);
            assertSame(replacement, first.getAppRookConfig());
            assertSame(SecurityProfile.PRODUCTION, first.getAppRookConfig().getSecurityProfile());
            assertSame(SecurityProfile.DEVELOPMENT, readProfile(reader, first));
            assertSame(SecurityProfile.PRODUCTION, readProfile(reader, second));
            assertEquals("application-specific label", first.getSecurityProfile());
        }
    }

    @Test
    void attachesEnabledTracingAfterCoreSuccessAndBeforeTheDeployedNotification() throws Exception {
        try (var runtime = new RuntimeProbe("trace-enabled", settings(SecurityProfile.DEVELOPMENT))) {
            var wrapper = launch(runtime, true, new ApplicationInitializer());
            assertSame(runtime, wrapper.started.get(8, SECONDS));
            var attached = assertInstanceOf(OpenTelemetryTracingProvider.class, wrapper.tracerAtNotification);
            assertSame(attached, runtime.tracer());

            assertAll(
                    () -> assertNull(runtime.tracerAtDeployEntry, "tracing must not be prepared before deploy"),
                    () -> assertNull(runtime.tracerBeforeCoreCallback, "Core must complete before tracer preparation"),
                    () -> assertEquals(1, runtime.attachments.size()),
                    () -> assertSame(SecurityProfile.DEVELOPMENT, runtime.attachments.getFirst().profile(),
                            "the selected profile must be available when the tracing provider attaches"),
                    () -> assertEquals(1, wrapper.successes.get()),
                    () -> assertEquals(0, wrapper.failures.get()));

            assertTracingStops(runtime, attached);
        }
    }

    @Test
    void invalidProfileDuringDeploymentNeverAttachesTracing() throws Exception {
        var invalid = new RejectableSettings();
        configure(invalid, SecurityProfile.DEVELOPMENT);
        try (var runtime = new RuntimeProbe("invalid-profile", invalid)) {
            invalid.failure = new IllegalArgumentException("invalid test securityProfile");
            var wrapper = launch(runtime, true, new ApplicationInitializer());
            assertSame(invalid.failure, assertStartupFailure(wrapper, runtime));
            assertNoTrace(runtime);
        }
    }

    @Test
    void conflictingJavaAndJsonSelectionsNeverAttachTracing() throws Exception {
        var conflicting = AppRookConfig.of(new JsonObject().put("securityProfile", "DEVELOPMENT"));
        configure(conflicting, null);
        try (var runtime = new RuntimeProbe("conflicting-profile", conflicting)) {
            conflicting.setSecurityProfile(SecurityProfile.LEGACY);
            var failure = assertStartupFailure(launch(runtime, true, new ApplicationInitializer()), runtime);
            assertInstanceOf(IllegalArgumentException.class, failure);
            assertTrue(failure.getMessage().contains("Conflicting Java and JSON securityProfile selections"));
            assertNoTrace(runtime);
        }
    }

    @Test
    void failedCoreDeploymentDoesNotAttachTracingEvenWithAValidProfile() throws Exception {
        try (var runtime = new RuntimeProbe("failed-core", settings(SecurityProfile.DEVELOPMENT))) {
            runtime.coreFailure = new IllegalStateException("synthetic Core startup failure");
            assertSame(runtime.coreFailure, assertStartupFailure(launch(runtime, true, new ApplicationInitializer()), runtime));
            assertNoTrace(runtime);
        }
    }

    @Test
    void explicitlyDisabledTracingLeavesNormalStartupAndRepeatedStopAvailable() throws Exception {
        try (var runtime = new RuntimeProbe("trace-disabled", settings(SecurityProfile.DEVELOPMENT))) {
            var wrapper = launch(runtime, false, new ApplicationInitializer());
            assertSame(runtime, wrapper.started.get(8, SECONDS));
            assertNull(wrapper.tracerAtNotification);
            assertNoTrace(runtime);
            runtime.stopAndWait();
            runtime.stopAndWait();
            assertNoTrace(runtime);
        }
    }

    @Test
    void laterStartupFailureClosesAnAlreadyPreparedExporter() throws Exception {
        var failure = new IllegalStateException("synthetic failure after tracing preparation");
        var initializer = new ApplicationInitializer() {
            @Override
            void completeDeployment(WiApplication runtime, JsonObject metricsSettings) {
                throw failure;
            }
        };
        try (var runtime = new RuntimeProbe("failure-after-preparation", settings(SecurityProfile.DEVELOPMENT))) {
            var wrapper = launch(runtime, true, initializer);
            assertSame(failure, assertStartupFailure(wrapper, runtime));
            assertEquals(1, runtime.attachments.size());
            var provider = assertInstanceOf(OpenTelemetryTracingProvider.class, runtime.attachments.getFirst().tracer());
            assertNull(runtime.tracer(), "startup failure must detach a prepared tracer before reporting the error");
            assertNull(provider.start(RuntimeTracer.Kind.HTTP_SERVER, "GET", null));
        }
    }

    private static void assertNoTrace(RuntimeProbe runtime) {
        assertAll(
                () -> assertNull(runtime.tracerAtDeployEntry),
                () -> assertNull(runtime.tracerBeforeCoreCallback),
                () -> assertEquals(List.of(), runtime.attachments, "no configured tracing provider may attach"),
                () -> assertNull(runtime.tracer()));
    }

    private static void assertTracingStops(RuntimeProbe runtime, OpenTelemetryTracingProvider attached) throws Exception {
        runtime.stopAndWait();
        runtime.stopAndWait();
        assertNull(runtime.tracer());
        assertNull(attached.start(RuntimeTracer.Kind.HTTP_SERVER, "GET", null));
        assertFalse(runtime.getContextEventLoopGroup().isShuttingDown());
        assertEquals(1, runtime.attachments.size());
    }

    private static Throwable assertStartupFailure(Wrapper wrapper, RuntimeProbe runtime) throws Exception {
        var failure = wrapper.failed.get(8, SECONDS);
        assertSame(runtime, wrapper.getApplication());
        assertEquals(1, wrapper.failures.get());
        assertEquals(0, wrapper.successes.get());
        return failure;
    }

    private static Wrapper launch(RuntimeProbe runtime, boolean tracingEnabled, ApplicationInitializer initializer)
            throws Exception {
        var wrapper = new Wrapper();
        wrapper.setApplication(runtime);
        var config = new JsonObject().put("tracingConfig", new JsonObject()
                .put("enabled", tracingEnabled)
                .put("sampleRatio", 0.0)
                .put("endpoint", "http://127.0.0.1:1/v1/traces"));
        initializer.setApplication(wrapper);
        initializer.setConfig(config);
        initializer.deploy();
        return wrapper;
    }

    private static void deployDirectly(RuntimeProbe runtime) throws Exception {
        var deployment = new CompletableFuture<AsyncResult<WiApplication>>();
        runtime.deploy(deployment::complete);
        var result = deployment.get(8, SECONDS);
        assertTrue(result.succeeded(), () -> String.valueOf(result.cause()));
    }

    private static AppRookConfig settings(SecurityProfile profile) {
        return configure(AppRookConfig.defaultConfig(), profile);
    }

    private static AppRookConfig configure(AppRookConfig config, SecurityProfile profile) {
        if (profile != null) config.setSecurityProfile(profile);
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        config.setCachePersistenceDirectory(null);
        return config;
    }

    private static Method requiredProfileReader() {
        try {
            return SecurityProfile.class.getMethod("forDeployment", WiApplication.class);
        } catch (NoSuchMethodException absent) {
            throw new AssertionError("SecurityProfile must expose public static forDeployment(WiApplication)", absent);
        }
    }

    private static SecurityProfile readProfile(Method method, WiApplication runtime) {
        try {
            return (SecurityProfile) method.invoke(null, runtime);
        } catch (InvocationTargetException failure) {
            if (failure.getCause() instanceof RuntimeException cause) throw cause;
            throw new AssertionError(failure.getCause());
        } catch (IllegalAccessException failure) {
            throw new AssertionError("The profile accessor must be public in a different package", failure);
        }
    }

    private static SecurityProfile selectedProfileDuringAttachment(WiApplication runtime) {
        try {
            return readProfile(SecurityProfile.class.getMethod("forDeployment", WiApplication.class), runtime);
        } catch (NoSuchMethodException | IllegalStateException unselected) {
            return null;
        }
    }

    private static final class RejectableSettings extends AppRookConfig {
        private IllegalArgumentException failure;

        @Override
        public SecurityProfile getSecurityProfile() {
            if (failure != null) throw failure;
            return super.getSecurityProfile();
        }
    }

    private static final class RuntimeProbe extends EventBusApplication implements AutoCloseable {
        private final List<TraceAttachment> attachments = new CopyOnWriteArrayList<>();
        private volatile RuntimeTracer tracerAtDeployEntry;
        private volatile RuntimeTracer tracerBeforeCoreCallback;
        private volatile IllegalStateException coreFailure;
        private volatile boolean started;

        RuntimeProbe(String name, AppRookConfig configuration) {
            super(name, configuration);
        }

        public String getSecurityProfile() {
            return "application-specific label";
        }

        @Override
        public <T extends WiApplication> void deploy(Handler<AsyncResult<T>> handler) {
            tracerAtDeployEntry = tracer();
            if (coreFailure != null) {
                handler.handle(Future.failedFuture(coreFailure));
                return;
            }
            super.<T>deploy(result -> {
                started = result.succeeded();
                tracerBeforeCoreCallback = tracer();
                handler.handle(result);
            });
        }

        @Override
        public void tracer(RuntimeTracer tracing) {
            super.tracer(tracing);
            if (tracing != null) {
                attachments.add(new TraceAttachment(tracing, selectedProfileDuringAttachment(this)));
            }
        }

        void stopAndWait() throws Exception {
            var completion = new CompletableFuture<AsyncResult<Void>>();
            stopApplication(completion::complete);
            var result = completion.get(8, SECONDS);
            assertTrue(result.succeeded(), () -> String.valueOf(result.cause()));
            started = false;
        }

        @Override
        public void close() throws Exception {
            try {
                if (started) stopAndWait();
            } finally {
                var context = getContextEventLoopGroup().shutdownGracefully(0, 1, SECONDS);
                var workers = getWorkerEventLoopGroup().shutdownGracefully(0, 1, SECONDS);
                context.get(5, SECONDS);
                workers.get(5, SECONDS);
            }
        }
    }

    private record TraceAttachment(RuntimeTracer tracer, SecurityProfile profile) {}

    private static final class Wrapper extends AbstractApplication {
        private final CompletableFuture<WiApplication> started = new CompletableFuture<>();
        private final CompletableFuture<Throwable> failed = new CompletableFuture<>();
        private final AtomicInteger successes = new AtomicInteger();
        private final AtomicInteger failures = new AtomicInteger();
        private volatile RuntimeTracer tracerAtNotification;

        @Override
        public void deployed(WiApplication runtime) {
            tracerAtNotification = runtime.tracer();
            successes.incrementAndGet();
            started.complete(runtime);
        }

        @Override
        public void stop(Handler<AsyncResult<Void>> handler) {
            getApplication().stopApplication(handler);
        }

        @Override
        public void onBuildException(Throwable failure) {
            failures.incrementAndGet();
            failed.complete(failure);
        }
    }
}
