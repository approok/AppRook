package com.approok.auth;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.approok.cache.QueueCache;
import com.approok.cache.QueueEntry;
import com.approok.cache.query.eval.EvalResult;
import com.approok.cache.query.expr.CacheQuery;
import com.approok.core.app.AppRookConfig;
import com.approok.core.app.WiApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.json.JsonObject;
import com.approok.security.AuthOptions;
import com.approok.security.CipherOptions;
import com.approok.security.JWTAuthProviderImpl;
import com.approok.security.Token;
import com.approok.security.type.Algorithms;
import com.approok.security.type.TokenStatus;
import com.approok.web.AbstractController;
import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.exceptions.TokenExpiredException;

class ManagedRevocationExpiryTest {
    private final String secret = UUID.randomUUID().toString();
    private LocalAuth app;

    private static final class LocalAuth extends AuthApplication {
        private final List<Handler<Void>> ticks = new ArrayList<>();

        LocalAuth(AppRookConfig config) {
            super("revocation-test", config);
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T extends WiApplication> WiApplication initEndPoint(Handler<AsyncResult<T>> handler) {
            handler.handle(Future.succeededFuture((T) this));
            return this;
        }

        @Override
        public WiApplication addRestController(AbstractController controller) {
            // This fixture uses the application cache and token provider without a listening HTTP server.
            return this;
        }

        @Override
        public long periodic(Handler<Void> action, long initialDelay, long period) {
            ticks.add(action);
            return ticks.size();
        }

        void tick() throws Exception {
            for (var action : List.copyOf(ticks)) action.handle(null);
            getWorkerEventLoopGroup().submit(() -> {}).get(5, TimeUnit.SECONDS);
        }
    }

    private void start(boolean managed) throws Exception {
        var config = AppRookConfig.defaultConfig();
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        app = new LocalAuth(config);
        app.setClusterConfig(new ClusterConfig("revocation-test"));
        app.setClustered(false);
        app.setAuthOptions(AuthOptions.secretAuothOptions(secret, Algorithms.HS256, managed, 0));
        var cipher = new CipherOptions();
        cipher.setUseConfiguredTransformation(true);
        app.setCipherOptions(cipher);
        var complete = new CompletableFuture<AsyncResult<AuthApplication>>();
        app.<AuthApplication>deploy(complete::complete);
        var deployed = complete.get(5, TimeUnit.SECONDS);
        assertTrue(deployed.succeeded(), () -> String.valueOf(deployed.cause()));
    }

    @AfterEach
    void close() throws Exception {
        if (app == null) return;
        if (app.eventBus() != null) app.eventBus().close();
        var context = app.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS);
        var workers = app.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS);
        context.get(5, TimeUnit.SECONDS);
        workers.get(5, TimeUnit.SECONDS);
    }

    private Token issue(String user, Instant expiry) throws Exception {
        var result = new CompletableFuture<AsyncResult<Token>>();
        app.getAuthProvider().generateToken(new JsonObject().put("userId", user).put("otpToken", false),
                null, expiry, null, result::complete);
        return result.get(5, TimeUnit.SECONDS).result();
    }

    private Token verify(String text) throws Exception {
        var result = new CompletableFuture<AsyncResult<Token>>();
        app.getAuthProvider().verifyToken(text, result::complete);
        return result.get(5, TimeUnit.SECONDS).result();
    }

    private void revoke(String text) throws Exception {
        var result = new CompletableFuture<AsyncResult<Void>>();
        app.getAuthProvider().revokeToken(text, result::complete);
        assertTrue(result.get(5, TimeUnit.SECONDS).succeeded());
    }

    @Test
    void logoutSurvivesProviderReplacementAndIsCollectedOnlyAfterSignedExpiry() throws Exception {
        start(true);
        var cache = app.getAuthProvider().getActiveTokens();
        var later = issue("later", Instant.now().plusSeconds(180));
        var normal = issue("normal", Instant.now().plusSeconds(180));
        revoke(later.getToken());
        var token = issue("early", Instant.now().plusSeconds(3));
        var key = "revoked:" + token.getId();
        assertTrue(verify(token.getToken()).isValid());
        revoke(token.getToken());
        revoke(token.getToken());
        assertEquals(TokenStatus.DELETED, cache.getValue(key).getStatus());
        long expiry = cache.getValue(key).getExpiresAt().toInstant().getEpochSecond();
        assertEquals(JWT.decode(token.getToken()).getExpiresAt().toInstant().getEpochSecond(), expiry);
        var previous = app.getAuthProvider();
        app.changeAuthProvider(new JWTAuthProviderImpl());
        assertNotSame(previous, app.getAuthProvider());
        assertSame(cache, app.getAuthProvider().getActiveTokens());
        app.getAuthProvider().deleteToken(token.getId(), true);
        app.tick();
        assertTrue(Instant.now().getEpochSecond() < expiry);
        assertNotNull(cache.getValue(key));
        assertFalse(verify(token.getToken()).isValid());
        assertTrue(verify(normal.getToken()).isValid());

        // These checks start while the signature is valid, but the store responds after cleanup.
        List<Runnable> pending = new ArrayList<>();
        previous.setActiveTokens(new QueueCache<>(null, app) {
            @Override
            public void query(CacheQuery query, Handler<AsyncResult<EvalResult<QueueEntry<Token.Meta>>>> handler) {
                pending.add(() -> cache.query(query, handler));
            }
        });
        List<AsyncResult<Token>> replies = new ArrayList<>();
        previous.verifyToken(token.getToken(), replies::add);
        previous.updateTokenClaim(token.getToken(), new JsonObject().put("userLang", "tr"), null, null, replies::add);
        assertEquals(2, pending.size());

        // The verifier compares whole seconds. Exercise the real signed expiry before the next tick.
        long delay = (expiry + 1) * 1000 - System.currentTimeMillis();
        if (delay > 0) Thread.sleep(delay);
        assertEquals(TokenExpiredException.class, verify(token.getToken()).getExceptionType());
        app.tick();
        assertFalse(cache.store().containsKey(key), "Expired revocation remained in the managed cache");
        pending.forEach(Runnable::run);
        assertEquals(2, replies.size());
        for (var reply : replies) {
            assertTrue(reply.succeeded());
            assertFalse(reply.result().isValid(), "A delayed cache lookup accepted an expired token");
        }
        assertFalse(cache.store().containsKey(token.getId()));
        assertFalse(verify(token.getToken()).isValid());
        assertNotNull(cache.getValue("revoked:" + later.getId()));
        assertFalse(verify(later.getToken()).isValid());
        assertTrue(verify(normal.getToken()).isValid());
    }

    @Test
    void existingTokenWithoutExpiryKeepsItsRevocation() throws Exception {
        start(true);
        String id = UUID.randomUUID().toString();
        String legacy = JWT.create().withHeader(Map.of("id", id))
                .withClaim("claim", new JsonObject().put("otpToken", false).put("userId", "legacy").encode())
                .sign(Algorithm.HMAC256(secret));
        assertTrue(verify(legacy).isValid());
        revoke(legacy);
        app.tick();
        var marker = app.getAuthProvider().getActiveTokens().getValue("revoked:" + id);
        assertNotNull(marker);
        assertNull(marker.getExpiresAt());
        assertFalse(verify(legacy).isValid());
    }

    private boolean validOnEventBus(String jwt) throws Exception {
        var result = new CompletableFuture<EventBusMessage>();
        app.eventBus().request(app.getAuthOptions().getTokenValidationAddress(),
                new JsonObject().put("token", jwt).put("path", "/auth/check"), result::complete);
        var response = result.get(5, TimeUnit.SECONDS);
        assertTrue(response.succeeded());
        return response.getPayload().toJsonObject().getBoolean("valid");
    }

    @Test
    void sessionValidationFollowsCutoverAndRetainsLegacyRevocationsAcrossProviderChanges() throws Exception {
        start(true);
        String legacy = JWT.create().withHeader(Map.of("id", UUID.randomUUID().toString()))
                .withClaim("claim", new JsonObject().put("otpToken", false).put("userId", "legacy").encode())
                .sign(Algorithm.HMAC256(secret));
        String oldId = UUID.randomUUID().toString();
        String revoked = JWT.create().withHeader(Map.of("id", oldId))
                .withClaim("claim", new JsonObject().put("otpToken", false).put("userId", "old").encode())
                .sign(Algorithm.HMAC256(secret));
        var cache = app.getAuthProvider().getActiveTokens();
        var fresh = issue("timed", Instant.now().plusSeconds(180));
        assertTrue(validOnEventBus(legacy));
        revoke(revoked);
        assertFalse(validOnEventBus(revoked));
        var marker = cache.getValue("revoked:" + oldId);
        assertNotNull(marker);
        var prior = app.getAuthProvider();
        var strict = AuthOptions.secretAuothOptions(secret, Algorithms.HS256, true, 0);
        strict.setRejectTokensWithoutExpiry(true);
        app.setAuthOptions(strict);
        app.changeAuthProvider(new JWTAuthProviderImpl());
        assertNotSame(prior, app.getAuthProvider());
        var oldResults = new ArrayList<AsyncResult<Token>>();
        prior.verifyToken(legacy, oldResults::add);
        assertFalse(oldResults.getFirst().result().isValid());
        app.tick();
        assertSame(marker, cache.getValue("revoked:" + oldId));
        assertFalse(validOnEventBus(legacy));
        assertFalse(validOnEventBus(revoked));
        assertTrue(validOnEventBus(fresh.getToken()));
        revoke(fresh.getToken());
        assertFalse(validOnEventBus(fresh.getToken()));
        app.getAuthOptions().setForceSingleToken(true);
        var first = issue("renew", Instant.now().plusSeconds(60));
        var replacement = issue("renew", Instant.now().plusSeconds(60));
        assertFalse(validOnEventBus(first.getToken()));
        assertTrue(validOnEventBus(replacement.getToken()));
        assertFalse(validOnEventBus(legacy));
    }

    @Test
    void statelessSessionValidationAlsoRequiresExpiryAfterCutover() throws Exception {
        start(false);
        String legacy = JWT.create().withHeader(Map.of("id", UUID.randomUUID().toString()))
                .withClaim("claim", new JsonObject().put("otpToken", false).encode())
                .sign(Algorithm.HMAC256(secret));
        assertTrue(validOnEventBus(legacy));
        app.getAuthOptions().setRejectTokensWithoutExpiry(true);
        assertFalse(validOnEventBus(legacy));
        assertTrue(validOnEventBus(issue("current", Instant.now().plusSeconds(60)).getToken()));
        assertNull(app.getAuthProvider().getActiveTokens());
        assertTrue(app.ticks.isEmpty());
    }

    @Test
    void cleanupDoesNotReplaceRenewedOrActiveMetadata() throws Exception {
        start(true);
        app.getAuthOptions().setForceSingleToken(true);
        var first = issue("renew", Instant.now().plusSeconds(60));
        var second = issue("renew", Instant.now().plusSeconds(60));
        app.tick();
        var cache = app.getAuthProvider().getActiveTokens();
        assertEquals(TokenStatus.RENEWED, cache.getValue(first.getId()).getStatus());
        assertFalse(verify(first.getToken()).isValid());
        assertTrue(verify(second.getToken()).isValid());
    }

    @Test
    void disabledManagementDoesNotInstallTokenMaintenance() throws Exception {
        start(false);
        assertNull(app.getAuthProvider().getActiveTokens());
        assertTrue(app.ticks.isEmpty());
        var token = issue("stateless", Instant.now().plusSeconds(60));
        assertTrue(verify(token.getToken()).isValid());
    }
}
