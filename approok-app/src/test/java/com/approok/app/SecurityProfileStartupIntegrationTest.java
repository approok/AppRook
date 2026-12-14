package com.approok.app;

import com.approok.core.app.AppRookConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.WiApplication;
import com.approok.core.app.WiLabsConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SuppressWarnings("deprecation")
class SecurityProfileStartupIntegrationTest {
    private static final String PROFILE_ENV = "APPROOK_SECURITY_PROFILE";
    private static final String REFERENCED_ENV = "APPROOK_TEST_PROFILE_SELECTION";
    private static final String INVALID_VALUE = "synthetic-unrecognized-profile";

    @TempDir
    Path directory;

    @Test
    void absentProfileDefaultsToProductionAcrossStartupPaths() {
        assertAll(
                () -> assertProfile("PRODUCTION", launchConfig(new JsonObject(), Map.of())),
                () -> assertProfile("PRODUCTION", launch(Map.of(), "builder")),
                () -> assertProfile("PRODUCTION", launch(Map.of(), "direct")));
    }

    @Test
    void legacySectionsDoNotImplyLegacyProfile() {
        assertAll(
                () -> assertProfile("PRODUCTION", launchConfig(
                        new JsonObject().put("wiLabsConfig", threadCounts()), Map.of())),
                () -> assertProfile("PRODUCTION", launchConfig(
                        new JsonObject().put("WiLabsConfig", threadCounts().encode()), Map.of())));
    }

    @Test
    void explicitLegacyProfileCanBeSelectedThroughJsonAndJava() {
        assertAll(
                () -> assertProfile("LEGACY", launchConfig(
                        new JsonObject().put("appRookConfig", settings("LEGACY")), Map.of())),
                () -> assertProfile("LEGACY", launch(Map.of(), "builder", "LEGACY")));
    }

    @Test
    void explicitEnvironmentSelectionWorksThroughAllStartupPaths() {
        var environment = Map.of(PROFILE_ENV, "DEVELOPMENT");
        assertAll(
                () -> assertProfile("DEVELOPMENT", launchConfig(new JsonObject(), environment)),
                () -> assertProfile("DEVELOPMENT", launch(environment, "builder")),
                () -> assertProfile("DEVELOPMENT", launch(environment, "direct")));
    }

    @Test
    void resolvedReferenceIsTheOnlyExplicitSelection() throws Exception {
        var root = new JsonObject().put("appRookConfig", settings(reference()));
        assertProfile("DEVELOPMENT", launchConfig(root, Map.of(REFERENCED_ENV, "DEVELOPMENT")));
    }

    @Test
    void resolvedReferenceAndMatchingExplicitSourcesAreAccepted() throws Exception {
        var root = new JsonObject()
                .put("appRookConfig", settings(reference()))
                .put("WiLabsConfig", settings("DEVELOPMENT").encode());
        assertProfile("DEVELOPMENT", launchConfig(root,
                Map.of(PROFILE_ENV, "DEVELOPMENT", REFERENCED_ENV, "DEVELOPMENT")));
    }

    @Test
    void explicitInvalidSelectionsStopTheConfigurationLauncher() {
        assertAll(
                invalidJson(null, Map.of()),
                invalidJson("", Map.of()),
                invalidJson("  ", Map.of()),
                invalidJson(false, Map.of()),
                invalidJson(INVALID_VALUE, Map.of()),
                invalidJson(reference(), Map.of()),
                invalidJson(reference() + " trailing text", Map.of(REFERENCED_ENV, "DEVELOPMENT")),
                invalidJson(reference(), Map.of(REFERENCED_ENV, INVALID_VALUE)));
    }

    @Test
    void runtimeSectionListCannotHideAnInvalidOrConflictingProfile() {
        assertAll(
                () -> assertRejected(launchConfig(runtimeSectionList(true), Map.of()), "wiLabsConfig"),
                () -> assertRejected(launchConfig(runtimeSectionList("PRODUCTION"), Map.of()), "wiLabsConfig"));
    }

    @Test
    void runtimeSectionListWithMatchingProfilesStillMergesOrdinarySettings() throws Exception {
        String output = launchConfig(runtimeSectionList("DEVELOPMENT"), Map.of());
        assertAll(
                () -> assertProfile("DEVELOPMENT", output),
                () -> assertTrue(output.lines().anyMatch("CONFIGURED_THREADS=1/3"::equals), output));
    }

    private static JsonObject runtimeSectionList(Object earlierProfile) {
        return new JsonObject().put("wiLabsConfig", new JsonArray()
                .add(settings(earlierProfile).put("workerThreadCount", 2))
                .add(new JsonObject().put("securityProfile", "DEVELOPMENT").put("workerThreadCount", 3)));
    }

    @Test
    void shadowedAliasCannotHideAnotherProfileSelection() {
        assertAll(
                () -> assertRejected(launchConfig(new JsonObject().put("appRookConfig", settings("PRODUCTION"))
                        .put("WiLabsConfig", settings("DEVELOPMENT").encode()), Map.of()), "wiLabsConfig"),
                () -> assertRejected(launchConfig(new JsonObject().put("appRookConfig", settings("PRODUCTION"))
                        .put("AppRookConfig", settings(null)), Map.of()), "appRookConfig"));
    }

    @Test
    void environmentAndProgrammaticSelectionsMustAgree() {
        var environment = Map.of(PROFILE_ENV, "DEVELOPMENT");
        assertAll(
                () -> assertProfile("DEVELOPMENT", launch(environment, "builder", "DEVELOPMENT")),
                () -> assertRejected(launch(environment, "builder", "LEGACY"), PROFILE_ENV));
    }

    @Test
    void invalidEnvironmentStopsConfigAndDirectJavaStartup() {
        var invalidEnvironment = Map.of(PROFILE_ENV, INVALID_VALUE);
        assertAll(
                () -> assertRejected(launchConfig(new JsonObject(), invalidEnvironment), PROFILE_ENV),
                () -> assertRejected(launch(invalidEnvironment, "direct"), PROFILE_ENV));
    }

    @Test
    void conflictingJsonAndEnvironmentLeaveConfiguredLogOutputUntouched() throws Exception {
        Path logDirectory = Files.createDirectory(directory.resolve("configured-logs"));
        var provider = new JsonObject().put("type", "FILE").put("format", "JSON_LINES")
                .put("localLogFilePath", logDirectory.toString()).put("maximumLocalFileCount", 1);
        var root = new JsonObject().put("appRookConfig", settings("PRODUCTION"))
                .put("logger", new JsonObject().put("providers", new JsonArray().add(provider)));

        assertAll(
                () -> assertRejected(launchConfig(root, Map.of(PROFILE_ENV, "DEVELOPMENT")), PROFILE_ENV),
                () -> {
                    try (var files = Files.list(logDirectory)) {
                        assertEquals(0, files.count(), "startup rejection must leave no log files");
                    }
                });
    }

    private Executable invalidJson(Object value, Map<String, String> environment) {
        return () -> assertRejected(launchConfig(new JsonObject()
                .put("appRookConfig", settings(value)), environment), "appRookConfig");
    }

    private static JsonObject threadCounts() {
        return new JsonObject().put("contextThreadCount", 1).put("workerThreadCount", 1);
    }

    private static JsonObject settings(Object value) {
        return threadCounts().put("securityProfile", value);
    }

    private static String reference() {
        return "$ENV(" + REFERENCED_ENV + ")";
    }

    private String launchConfig(JsonObject root, Map<String, String> environment) throws Exception {
        Path config = Files.createTempFile(directory, "startup-", ".json");
        root.put("name", "profile-startup").put("type", "EventBusApp")
                .put("eventBusConfig", new JsonObject());
        Files.writeString(config, root.encode());
        return launch(environment, "config", config.toString());
    }

    private String launch(Map<String, String> environment, String... arguments) throws Exception {
        String java = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        String[] command = {Path.of(System.getProperty("java.home"), "bin", java).toString(),
                "-XX:ActiveProcessorCount=2", "-cp", classpath, Probe.class.getName()};
        var builder = new ProcessBuilder(command);
        builder.command().addAll(Arrays.asList(arguments));
        builder.environment().remove(PROFILE_ENV);
        builder.environment().remove(REFERENCED_ENV);
        builder.environment().putAll(environment);

        Path output = Files.createTempFile(directory, "startup-", ".log");
        var process = builder.redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            assertTrue(process.waitFor(30, SECONDS), "the startup probe should exit after cleanup");
            String result = new String(Files.readAllBytes(output), StandardCharsets.UTF_8);
            assertEquals(0, process.exitValue(), result);
            return result;
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly().waitFor(5, SECONDS);
            }
        }
    }

    private static void assertProfile(String profile, String output) {
        assertTrue(output.lines().anyMatch(("EFFECTIVE_PROFILE=" + profile)::equals), output);
    }

    private static void assertRejected(String output, String source) {
        assertFalse(output.contains("RUNTIME_STARTED"), "start callback completed for a rejected configuration");
        assertFalse(output.contains("EVENT_BUS_INITIALIZED"), "event bus initialized before profile rejection");
        assertTrue(output.contains("STARTUP_REJECTED"), output);
        assertFalse(output.contains(INVALID_VALUE), "startup diagnostics revealed the supplied value");
        String normalized = output.toLowerCase(Locale.ROOT);
        assertTrue(normalized.contains("securityprofile") || normalized.contains(PROFILE_ENV.toLowerCase(Locale.ROOT)),
                "diagnostics should name the profile field or environment variable");
        assertTrue(normalized.contains(source.toLowerCase(Locale.ROOT)), "diagnostics should name the selection source");
    }

    public static final class Probe {
        public static void main(String[] args) throws Exception {
            Startup startup;
            try {
                startup = switch (args[0]) {
                    case "config" -> launchConfig(args[1]);
                    case "builder", "direct" -> launchJava(args);
                    default -> throw new IllegalArgumentException("Unknown startup probe");
                };
            } catch (ClassNotFoundException | NoSuchMethodException | NoSuchFieldException missingProfileApi) {
                System.out.println("PROFILE_SETTER_API_MISSING");
                return;
            }
            WiApplication app = startup.application();
            try {
                if (startup.failure() == null) {
                    System.out.println("RUNTIME_STARTED");
                    try {
                        var accessor = WiLabsConfig.class.getMethod("getSecurityProfile");
                        var profile = (Enum<?>) accessor.invoke(app.getAppRookConfig());
                        System.out.println("EFFECTIVE_PROFILE=" + profile.name());
                    } catch (NoSuchMethodException missingProfileApi) {
                        System.out.println("PROFILE_GETTER_API_MISSING");
                    }
                } else {
                    System.out.println("STARTUP_REJECTED");
                    if (app != null && app.eventBus() != null) {
                        System.out.println("EVENT_BUS_INITIALIZED");
                    }
                    startup.failure().printStackTrace(System.out);
                }
            } finally {
                if (app != null) stop(app);
            }
        }

        private static Startup launchConfig(String config) throws Exception {
            AbstractApplication.init(ConfigLaunch.class, new String[]{"-c", "--f", config});
            return ConfigLaunch.outcome.get(12, SECONDS);
        }

        private static Startup launchJava(String[] args) throws Exception {
            var config = AppRookConfig.of(threadCounts());
            if (args.length == 2) {
                var profile = (Enum<?>) Class.forName("com.approok.core.app.SecurityProfile")
                        .getField(args[1]).get(null);
                WiLabsConfig.class.getMethod("setSecurityProfile", profile.getDeclaringClass()).invoke(config, profile);
            }

            EventBusApplication app;
            try {
                if (args[0].equals("builder")) {
                    var built = new CompletableFuture<AsyncResult<EventBusApplication>>();
                    ApplicationBuilder.standart().name("profile-java").setAppRookConfig(config)
                            .build(EventBusApplication.class, built::complete);
                    var outcome = built.get(8, SECONDS);
                    if (outcome.failed()) return new Startup(null, outcome.cause());
                    app = outcome.result();
                } else {
                    app = new EventBusApplication("profile-java", config);
                }
            } catch (IllegalArgumentException failure) {
                return new Startup(null, failure);
            }

            var deployed = new CompletableFuture<AsyncResult<EventBusApplication>>();
            app.deploy(deployed::complete);
            return new Startup(app, deployed.get(8, SECONDS).cause());
        }

        private static void stop(WiApplication app) throws Exception {
            try {
                if (app.eventBus() != null) {
                    var stopped = new CompletableFuture<AsyncResult<Void>>();
                    app.stopApplication(stopped::complete);
                    var outcome = stopped.get(8, SECONDS);
                    if (outcome.failed()) throw new IllegalStateException("Test runtime shutdown failed", outcome.cause());
                }
            } finally {
                var context = app.getContextEventLoopGroup().shutdownGracefully(0, 1, SECONDS);
                var workers = app.getWorkerEventLoopGroup().shutdownGracefully(0, 1, SECONDS);
                context.get(5, SECONDS);
                workers.get(5, SECONDS);
            }
        }
    }

    public static final class ConfigLaunch extends AbstractApplication {
        private static final CompletableFuture<Startup> outcome = new CompletableFuture<>();

        @Override
        public void deployed(WiApplication app) {
            var config = app.getAppRookConfig();
            System.out.println("CONFIGURED_THREADS=" + config.getContextThreadCount() + "/" + config.getWorkerThreadCount());
            outcome.complete(new Startup(app, null));
        }

        @Override
        public void onBuildException(Throwable error) {
            outcome.complete(new Startup(getApplication(), error));
        }

        @Override
        public void stop(Handler<AsyncResult<Void>> handler) {
            getApplication().stopApplication(handler);
        }
    }

    private record Startup(WiApplication application, Throwable failure) {}
}
