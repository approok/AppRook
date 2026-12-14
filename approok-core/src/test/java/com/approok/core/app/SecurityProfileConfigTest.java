package com.approok.core.app;

import com.approok.core.async.AsyncResult;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SuppressWarnings("deprecation")
class SecurityProfileConfigTest {
    @Test
    void modernViewReadsAndWritesTheOriginalJavaProfileSelection() throws Exception {
        var profileType = assertDoesNotThrow(() -> Class.forName("com.approok.core.app.SecurityProfile"),
                "the Java configuration must expose the security profile type");
        var development = profileType.getField("DEVELOPMENT").get(null);
        var legacyProfile = profileType.getField("LEGACY").get(null);
        var setProfile = WiLabsConfig.class.getMethod("setSecurityProfile", profileType);
        var getProfile = WiLabsConfig.class.getMethod("getSecurityProfile");

        var legacy = WiLabsConfig.defaultConfig();
        var view = AppRookConfig.fromLegacy(legacy);
        setProfile.invoke(legacy, development);
        assertSame(development, getProfile.invoke(view));

        setProfile.invoke(view, legacyProfile);
        assertSame(legacyProfile, getProfile.invoke(legacy));
    }


    @Test
    void runningApplicationsKeepIndependentProfilesAndTheOriginalLiveConfiguration() throws Exception {
        var profileType = Class.forName("com.approok.core.app.SecurityProfile");
        var development = profileType.getField("DEVELOPMENT").get(null);
        var legacyProfile = profileType.getField("LEGACY").get(null);
        var setProfile = WiLabsConfig.class.getMethod("setSecurityProfile", profileType);
        var getConfiguredProfile = WiLabsConfig.class.getMethod("getSecurityProfile");

        var legacy = WiLabsConfig.defaultConfig();
        legacy.setContextThreadCount(1);
        legacy.setWorkerThreadCount(1);
        var view = AppRookConfig.fromLegacy(legacy);
        setProfile.invoke(view, development);

        var first = new EventBusApplication("first-profile", view);
        try {
            deploy(first);
            assertSame(view, first.getAppRookConfig());
            assertSame(legacy, first.getWiLabsConfig());

            assertDoesNotThrow(() -> setProfile.invoke(first.getAppRookConfig(), legacyProfile),
                    "the configuration remains mutable after startup");
            assertSame(legacyProfile, getConfiguredProfile.invoke(legacy));
            assertSame(legacyProfile, getConfiguredProfile.invoke(view));
            var getActiveProfile = assertDoesNotThrow(
                    () -> WiApplication.class.getDeclaredMethod("deploymentSecurityProfile"),
                    "the application must expose its startup profile within the package");
            assertSame(development, getActiveProfile.invoke(first));

            var second = new EventBusApplication("second-profile", view);
            try {
                deploy(second);
                assertSame(view, first.getAppRookConfig());
                assertSame(view, second.getAppRookConfig());
                assertSame(legacy, second.getWiLabsConfig());
                assertSame(legacyProfile, getActiveProfile.invoke(second));
                assertSame(development, getActiveProfile.invoke(first));
            } finally {
                stop(second);
            }
        } finally {
            stop(first);
        }
    }

    private static void deploy(EventBusApplication app) throws Exception {
        var deployed = new CompletableFuture<AsyncResult<EventBusApplication>>();
        app.deploy(deployed::complete);
        var result = deployed.get(8, SECONDS);
        assertTrue(result.succeeded(), () -> String.valueOf(result.cause()));
    }

    private static void stop(EventBusApplication app) throws Exception {
        try {
            if (app.eventBus() != null) {
                var stopped = new CompletableFuture<AsyncResult<Void>>();
                app.stopApplication(stopped::complete);
                var result = stopped.get(8, SECONDS);
                assertTrue(result.succeeded(), () -> String.valueOf(result.cause()));
            }
        } finally {
            var context = app.getContextEventLoopGroup().shutdownGracefully(0, 1, SECONDS);
            var workers = app.getWorkerEventLoopGroup().shutdownGracefully(0, 1, SECONDS);
            context.get(5, SECONDS);
            workers.get(5, SECONDS);
        }
    }
}
