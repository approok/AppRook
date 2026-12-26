package com.approok.auth;

import static org.junit.jupiter.api.Assertions.*;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.approok.core.app.AppRookConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.eventbus.EventBus;
import com.approok.core.eventbus.EventBusConfig;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.security.AbstractJWTAuthProvider;
import com.approok.security.AuthOptions;
import com.approok.security.Cipher;
import com.approok.security.CipherOptions;
import com.approok.security.JWTAuthProviderImpl;
import com.approok.security.type.Algorithms;

class AuthApplicationReloadTest {
    private static final class LocalAuth extends AuthApplication {
        LocalAuth(AppRookConfig config) {
            super("reload-test", config);
            eventBus = new EventBus(this, new EventBusConfig());
            setAuthOptions(new AuthOptions());
            setAuthProvider(new JWTAuthProviderImpl());
            setCipherOptions(CipherOptions.defaultCipherOptions());
            setCipher(new Cipher());
        }
    }

    private static LocalAuth localAuth() {
        var config = new AppRookConfig();
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        return new LocalAuth(config);
    }

    private final LocalAuth app = localAuth();

    @AfterEach
    void release() {
        app.eventBus().close();
        app.getContextEventLoopGroup().shutdownGracefully(0, 2, TimeUnit.SECONDS).syncUninterruptibly();
        app.getWorkerEventLoopGroup().shutdownGracefully(0, 2, TimeUnit.SECONDS).syncUninterruptibly();
    }

    private static JsonObject update(JsonObject options) {
        return new JsonObject().put("auth", new JsonObject().put("authOptions", options));
    }

    private void assertRejectedOnce(JsonObject config) throws Exception {
        var provider = app.getAuthProvider();
        var options = app.getAuthOptions();
        var cipher = app.getCipher();
        var completions = new AtomicInteger();
        var outcome = new CompletableFuture<AsyncResult<Boolean>>();
        app.runConfiguration(config, result -> {
            completions.incrementAndGet();
            outcome.complete(result);
        });
        var result = outcome.get(3, TimeUnit.SECONDS);
        assertTrue(result.failed());
        assertNotNull(result.cause());
        assertEquals(1, completions.get());
        assertSame(provider, app.getAuthProvider());
        assertSame(options, app.getAuthOptions());
        assertSame(cipher, app.getCipher());
        assertFalse(app.eventBus().getLocalConsumers().containTopic(options.getTokenValidationAddress()));
    }

    @Test
    void rejectsMalformedOptionsOnce() throws Exception {
        assertRejectedOnce(update(new JsonObject().put("otpConfig", 17)));
    }

    @Test
    void cutoverSurvivesIncompleteReloadAndProviderReplacement() throws Exception {
        var active = app.getAuthOptions();
        active.setRejectTokensWithoutExpiry(true);
        for (var settings : new JsonObject[] { new JsonObject(), new JsonObject().put("rejectTokensWithoutExpiry", false) }) {
            var result = new CompletableFuture<AsyncResult<Boolean>>();
            app.runConfiguration(update(settings), result::complete);
            var failure = result.get(3, TimeUnit.SECONDS);
            assertTrue(failure.failed());
            assertTrue(failure.cause().getMessage().contains("rejectTokensWithoutExpiry"));
            assertSame(active, app.getAuthOptions());
        }
        assertThrows(IllegalArgumentException.class, () -> app.setAuthProvider(new JWTAuthProviderImpl()));
        assertThrows(IllegalArgumentException.class, () -> app.setAuthOptions(new AuthOptions()));
        assertTrue(app.getAuthOptions().isRejectTokensWithoutExpiry());
    }

    @Test
    void signingSuccessDoesNotPublishPartialStateWhenLegacyStoreIsMissing() throws Exception {
        var options = AuthOptions.secretAuothOptions(UUID.randomUUID().toString(), Algorithms.HS256);
        var input = new JsonObject(Json.encode(options));
        var decoded = AuthOptions.of(input);
        assertNull(decoded.getSslConfig());
        assertNotNull(AbstractJWTAuthProvider.create(app, decoded));
        assertRejectedOnce(update(input));
    }

    @Test
    void callbackExceptionIsNotReportedAsAnotherReloadFailure() {
        var failure = new IllegalStateException("test callback");
        var calls = new AtomicInteger();
        var thrown = assertThrows(IllegalStateException.class, () ->
            app.runConfiguration(update(new JsonObject().put("otpConfig", 17)), result -> {
                calls.incrementAndGet();
                assertTrue(result.failed());
                throw failure;
            }));
        assertSame(failure, thrown);
        assertEquals(1, calls.get());
    }

    @Test
    void absentAuthOptionsReportNoChangeOnce() throws Exception {
        var calls = new AtomicInteger();
        var outcome = new CompletableFuture<AsyncResult<Boolean>>();
        app.runConfiguration(new JsonObject(), result -> {
            calls.incrementAndGet();
            outcome.complete(result);
        });
        var result = outcome.get(3, TimeUnit.SECONDS);
        assertTrue(result.succeeded());
        assertEquals(Boolean.FALSE, result.result());
        assertEquals(1, calls.get());
    }
}
