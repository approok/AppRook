package com.approok.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import com.approok.core.app.AppRookConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.WiApplication;
import com.approok.core.app.WiLabsConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonObject;
import com.approok.web.http.route.HttpRouter;

@SuppressWarnings("deprecation")
class AppRookConfigBootstrapTest {
    @Test
    void bootstrapUsesTheFirstPresentSectionInPriorityOrder() throws IOException {
        List<String> names = List.of("appRookConfig", "AppRookConfig", "wiLabsConfig", "WiLabsConfig");
        for (int first = 0; first < names.size(); first++) {
            JsonObject root = profile();
            for (int i = names.size() - 1; i > first; i--) {
                root.put(names.get(i), threadCounts(i + 1).put("cachePersistenceDirectory", "shadowed"));
            }
            String section = names.get(first);
            root.put(section, threadCounts(first + 1));
            try (var launch = new Launch(root)) {
                assertNull(launch.failure, section);
                var config = launch.getApplication().getAppRookConfig();
                assertEquals(first + 1, config.getWorkerThreadCount(), section);
                assertNull(config.getCachePersistenceDirectory(), section);
                assertSame(config, launch.getApplication().getWiLabsConfig(), section);
            }
        }
    }

    @Test
    void bootstrapRejectsInvalidWinningSectionEvenWhenThereIsAValidAlias() throws IOException {
        var root = profile().put("appRookConfig", false).put("wiLabsConfig", threadCounts(1));
        try (var launch = new Launch(root)) {
            assertNull(launch.getApplication());
            var error = assertInstanceOf(IllegalArgumentException.class, launch.failure);
            assertEquals("appRookConfig must be an object", error.getMessage());
        }
    }

    @Test
    void legacyJsonTextSectionStillLoads() throws IOException {
        try (var launch = new Launch(profile().put("wiLabsConfig", threadCounts(2).encode()))) {
            assertNull(launch.failure);
            assertEquals(2, launch.getApplication().getAppRookConfig().getWorkerThreadCount());
        }
    }

    @Test
    void builderAndRouterKeepCustomLegacyRuntimeAndConfigurationIdentity() {
        var config = WiLabsConfig.of(threadCounts(1));
        var app = build(ApplicationBuilder.standart().setWiAppConfig(config), DirectLegacyApplication.class);
        try {
            var router = new HttpRouter(app);
            assertSame(app, router.getApplication());
            assertSame(app, router.getWebSecurity().getContext());
            assertSame(config, app.getWiLabsConfig());
            assertSame(config, AppRookConfig.toLegacy(app.getAppRookConfig()));
        } finally {
            shutdown(app);
        }
    }

    @Test
    void builderRetainsLegacyConstructorAndPassesTheOriginalSettings() {
        var legacy = WiLabsConfig.of(threadCounts(1));
        var builder = ApplicationBuilder.standart().setWiAppConfig(legacy);
        var app = build(builder, LegacyApplication.class);
        try {
            assertSame(legacy, app.getWiLabsConfig());
            var view = builder.getAppRookConfig();
            assertSame(view, app.getAppRookConfig());
            view.setCacheJournalMaxBytes(4096);
            assertEquals(4096, legacy.getCacheJournalMaxBytes());
        } finally {
            shutdown(app);
        }
    }

    @Test
    void builderAcceptsOnlyCanonicalOrOnlyLegacyConstructorsAndPrefersMatchingOverloads() {
        var modern = AppRookConfig.of(threadCounts(1));
        var legacy = WiLabsConfig.of(threadCounts(1));
        var builder = ApplicationBuilder.standart();
        var legacyFromModern = build(builder.setAppRookConfig(modern), LegacyApplication.class);
        try {
            assertSame(modern, legacyFromModern.getWiLabsConfig());
        } finally {
            shutdown(legacyFromModern);
        }
        var modernFromLegacy = build(builder.setWiAppConfig(legacy), CanonicalApplication.class);
        try {
            assertSame(legacy, modernFromLegacy.getWiLabsConfig());
        } finally {
            shutdown(modernFromLegacy);
        }
        var modernOverload = build(builder.setAppRookConfig(modern), BothConstructors.class);
        try {
            assertEquals("canonical", modernOverload.selected);
            assertSame(modern, modernOverload.getAppRookConfig());
        } finally {
            shutdown(modernOverload);
        }
        var legacyOverload = build(builder.setWiAppConfig(legacy), BothConstructors.class);
        try {
            assertEquals("legacy", legacyOverload.selected);
            assertSame(legacy, legacyOverload.getWiLabsConfig());
        } finally {
            shutdown(legacyOverload);
        }
    }

    private static JsonObject profile() {
        return new JsonObject().put("name", "runtime-config-test").put("type", "EventBusApp")
                .put("eventBusConfig", new JsonObject());
    }

    private static JsonObject threadCounts(int workers) {
        return new JsonObject().put("contextThreadCount", 1).put("workerThreadCount", workers);
    }

    private static <T extends WiApplication> T build(ApplicationBuilder builder, Class<T> type) {
        var result = new AtomicReference<AsyncResult<T>>();
        builder.name("config-builder-test").build(type, result::set);
        var completed = result.get();
        assertNotNull(completed);
        assertTrue(completed.succeeded(), () -> String.valueOf(completed.cause()));
        return completed.result();
    }

    private static void shutdown(WiApplication app) {
        app.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
        app.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
    }

    private static final class Launch extends AbstractApplication implements AutoCloseable {
        private Throwable failure;

        private Launch(JsonObject config) throws IOException {
            var initializer = new ApplicationInitializer(new String[0], this);
            initializer.setConfig(config);
            setConfig(config);
            initializer.build();
        }

        @Override public void built(WiApplication app) {}
        @Override public void deployed(WiApplication app) {}
        @Override public void stop(Handler<AsyncResult<Void>> handler) {}
        @Override public void onBuildException(Throwable error) { failure = error; }
        @Override public void close() {
            if (getApplication() != null) {
                shutdown(getApplication());
            }
        }
    }

    public static final class DirectLegacyApplication extends WiApplication {
        public DirectLegacyApplication(String name, WiLabsConfig config) {
            super(name, config);
        }

        @Override public void initAttributes(Map<String, Object> attributes) {}
    }

    public static final class LegacyApplication extends EventBusApplication {
        public LegacyApplication(String name, WiLabsConfig config) {
            super(name, config);
        }
    }

    public static final class CanonicalApplication extends EventBusApplication {
        public CanonicalApplication(String name, AppRookConfig config) {
            super(name, config);
        }
    }

    public static final class BothConstructors extends EventBusApplication {
        private final String selected;

        public BothConstructors(String name, AppRookConfig config) {
            super(name, config);
            selected = "canonical";
        }

        public BothConstructors(String name, WiLabsConfig config) {
            super(name, config);
            selected = "legacy";
        }
    }
}
