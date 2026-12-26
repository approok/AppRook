package com.approok.auth;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;

import com.approok.cache.QueueCache;
import com.approok.cache.QueueEntry;
import com.approok.cache.query.eval.CacheQueryEvaluator;
import com.approok.cache.query.eval.EvalResult;
import com.approok.cache.query.expr.CacheQuery;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;
import com.approok.core.json.JsonObject;
import com.approok.core.lang.MemoryLangProvider;
import com.approok.security.AbstractJWTAuthProvider;
import com.approok.security.AuthOptions;
import com.approok.security.SecureObject;
import com.approok.security.Token;
import com.approok.security.type.Algorithms;
import com.approok.security.user.AbstractUser;
import com.approok.security.user.UserRepository;
import com.approok.security.utils.UtilOTP;
import com.approok.web.http.HttpRequest;
import com.approok.web.http.HttpRoutingContext;
import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;

import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.util.CharsetUtil;

class AuthRejectionAndLogoutTest {
    @Test
    void legacyHttpValidationPreservesMissingDatesUntilCutover() throws Exception {
        withAuth((auth, controller, repository) -> {
            var issued = Instant.now().minusSeconds(60).truncatedTo(ChronoUnit.SECONDS);
            var legacy = signedRequest(auth, issued, null);
            var undated = signedRequest(auth, null, null);
            assertDates(post(controller::verifyToken, "/verifyToken", legacy), issued, null);
            assertDates(post(controller::verifyToken, "/verifyToken", undated), null, null);
            auth.getAuthOptions().setRejectTokensWithoutExpiry(true);
            assertEquals(401, post(controller::verifyToken, "/verifyToken", legacy).status());
            assertEquals(401, post(controller::verifyToken, "/verifyToken", undated).status());
        });
    }

    @Test
    void timedHttpValidationKeepsDatesAndRejectionsAcrossCutover() throws Exception {
        withAuth((auth, controller, repository) -> {
            var issued = Instant.now().minusSeconds(60).truncatedTo(ChronoUnit.SECONDS);
            var expiry = issued.plusSeconds(300);
            var timed = signedRequest(auth, issued, expiry);
            var noIssuedAt = signedRequest(auth, null, expiry);
            var expired = signedRequest(auth, issued, issued.plusSeconds(10));
            var invalid = new JsonObject().put("token", "invalid");
            for (boolean strict : List.of(false, true)) {
                auth.getAuthOptions().setRejectTokensWithoutExpiry(strict);
                assertDates(post(controller::verifyToken, "/verifyToken", timed), issued, expiry);
                assertDates(post(controller::verifyToken, "/verifyToken", noIssuedAt), null, expiry);
                assertEquals(401, post(controller::verifyToken, "/verifyToken", expired).status());
                assertEquals(401, post(controller::verifyToken, "/verifyToken", invalid).status());
            }
        });
    }

    @Test
    void managedHttpClaimUpdateAcceptsOnlyEligibleSessions() throws Exception {
        withAuth((auth, controller, repository) -> {
            auth.getAuthOptions().setManageTokens(true);
            auth.getAuthProvider().setActiveTokens(new LocalTokenCache());
            var issued = Instant.now().minusSeconds(60).truncatedTo(ChronoUnit.SECONDS);
            var expiry = issued.plusSeconds(300);
            var legacy = signedRequest(auth, issued, null);
            var revoked = signedRequest(auth, issued, null);
            var timed = signedRequest(auth, issued, expiry);
            assertDates(post(controller::changeTokenClaim, "/changeTokenClaim", legacy), issued, null);
            assertDates(post(controller::verifyToken, "/verifyToken", revoked), issued, null);
            assertEquals(204, post(controller::logout, "/logout", revoked).status());
            for (boolean strict : List.of(false, true)) {
                auth.getAuthOptions().setRejectTokensWithoutExpiry(strict);
                assertEquals(401, post(controller::verifyToken, "/verifyToken", revoked).status());
                assertEquals(401, post(controller::changeTokenClaim, "/changeTokenClaim", revoked).status());
                assertDates(post(controller::changeTokenClaim, "/changeTokenClaim", timed), issued, expiry);
            }
            assertEquals(401, post(controller::changeTokenClaim, "/changeTokenClaim", legacy).status());
            assertEquals(204, post(controller::logout, "/logout", timed).status());
            assertEquals(401, post(controller::verifyToken, "/verifyToken", timed).status());
        });
    }

    @Test
    void missingProviderRemainsAnHttpServerError() throws Exception {
        withAuth((auth, controller, repository) -> {
            auth.setAuthProvider(null);
            var request = new JsonObject().put("token", "unused");
            assertEquals(500, post(controller::verifyToken, "/verifyToken", request).status());
        });
    }

    private static JsonObject signedRequest(AuthApplication auth, Instant issued, Instant expiry) {
        var claim = new JsonObject().put("userId", "local-user").put("userName", "local-name").put("otpToken", false);
        var builder = JWT.create().withHeader(Map.of("id", UUID.randomUUID().toString()))
                .withClaim("claim", claim.encode());
        if (issued != null) builder.withIssuedAt(Date.from(issued));
        if (expiry != null) builder.withExpiresAt(Date.from(expiry));
        String signed = builder.sign(Algorithm.HMAC256(auth.getAuthOptions().getHMACSecret()));
        return new JsonObject().put("token", signed).put("claim", new JsonObject().put("userLang", "tr"));
    }

    private static void assertDates(Response response, Instant issued, Instant expiry) {
        assertEquals(200, response.status());
        var body = new JsonObject(response.body());
        assertEquals("succeeded", body.getString("status"));
        assertEquals("local-name", body.getString("userName"));
        assertTrue(body.containsKey("expiresAt"));
        assertTrue(body.containsKey("issuedAt"));
        assertEquals(expiry == null ? null : expiry.toString(), body.getValue("expiresAt"));
        assertEquals(issued == null ? null : issued.toString(), body.getValue("issuedAt"));
    }

    private static final class LocalTokenCache extends QueueCache<Token.Meta> {
        LocalTokenCache() { super(null, null); }

        @Override
        public synchronized Future<QueueEntry<Token.Meta>> put(Object key, QueueEntry<Token.Meta> value) {
            store().put(key, value);
            return Future.succeededFuture(value);
        }

        @Override
        public void query(CacheQuery query, Handler<AsyncResult<EvalResult<QueueEntry<Token.Meta>>>> handler) {
            var evaluator = CacheQueryEvaluator.<QueueEntry<Token.Meta>>newInstance();
            handler.handle(Future.succeededFuture(evaluator.evaluate(store(), query)));
        }
    }

    @Test
    void cutoverRejectsLegacyVerificationClaimUpdateAndOtpContinuation() throws Exception {
        withAuth((auth, controller, repository) -> {
            var user = new AbstractUser() {};
            user.setId("local-user");
            user.setUserName("local-name");
            user.setOtpKey(SecureObject.base64(UtilOTP.generateSecretKey()));
            repository.setUsers(List.of(user));
            var claim = new JsonObject().put("userId", user.getId()).put("otpToken", true);
            String legacy = JWT.create().withHeader(Map.of("id", UUID.randomUUID().toString()))
                    .withClaim("claim", claim.encode()).sign(Algorithm.HMAC256(auth.getAuthOptions().getHMACSecret()));
            auth.getAuthOptions().setRejectTokensWithoutExpiry(true);
            var request = new JsonObject().put("token", legacy).put("claim", claim);
            assertEquals(401, post(controller::verifyToken, "/verifyToken", request).status());
            assertEquals(501, post(controller::logout, "/logout", request).status());
            auth.getAuthOptions().setManageTokens(true);
            assertEquals(401, post(controller::changeTokenClaim, "/changeTokenClaim", request).status());
            assertEquals(401, post(controller::logout, "/logout", request).status());

            var otp = new ControllerAuthOTP();
            otp.setWiApplication(auth);
            var response = post(ctx -> {
                ctx.data().put("auth", new JsonObject().put("raw", legacy).put("claim", claim));
                otp.checkOTPCode(ctx);
            }, "/otp/checkOTPCode", new JsonObject().put("otpCode", "000000"));
            assertEquals(401, response.status());
            assertFalse(response.body().contains(legacy));
            assertTrue(response.body().contains("Invalid token"));
            assertNull(auth.getAuthProvider().getActiveTokens());
        });
    }

    @Test
    @SuppressWarnings("unchecked")
    void validationObserverCanSeeButCannotReverseCutoverRejection() throws Exception {
        withAuth((auth, controller, repository) -> {
            var signed = new ArrayList<AsyncResult<Token>>();
            var claim = new JsonObject().put("userName", "local").put("otpToken", false);
            auth.getAuthProvider().generateToken(claim, null, Instant.now().plusSeconds(60), Instant.now(), signed::add);
            Token current = signed.getFirst().result();
            var decisions = new ArrayList<Boolean>();
            var type = AuthApplicationSPI.class;
            auth.setAuthApplicationSPI((AuthApplicationSPI) Proxy.newProxyInstance(type.getClassLoader(),
                    new Class<?>[] {type}, (proxy, method, args) -> {
                        assertEquals("tokenValidated", method.getName());
                        decisions.add((Boolean) args[1]);
                        ((Handler<AsyncResult<Token>>) args[2]).handle(Future.succeededFuture(current));
                        return null;
                    }));
            String legacy = JWT.create().withHeader(Map.of("id", UUID.randomUUID().toString()))
                    .withClaim("claim", claim.encode()).sign(Algorithm.HMAC256(auth.getAuthOptions().getHMACSecret()));
            auth.getAuthOptions().setRejectTokensWithoutExpiry(true);
            var reply = post(controller::verifyToken, "/verifyToken", new JsonObject().put("token", legacy));
            assertEquals(401, reply.status());
            assertEquals(List.of(false), decisions);
            var approved = new ArrayList<AsyncResult<Token>>();
            auth.validateWithSpi(current, approved::add);
            assertSame(current, approved.getFirst().result());
            assertEquals(List.of(false, true), decisions);
        });
    }

    @Test
    void failedPasswordResponsesIgnoreAccountPresenceAndSecondFactorSettings() throws Exception {
        withAuth((auth, controller, repository) -> {
            var user = new AbstractUser() {};
            user.setId("account-id");
            user.setUserName("existing-account");
            user.setPassword(SecureObject.pbkdf2(UUID.randomUUID().toString()));
            user.setOtpKey(SecureObject.base64(UUID.randomUUID().toString()));
            repository.setUsers(List.of(user));
            var wrong = new JsonObject().put("userName", user.getUserName()).put("password", UUID.randomUUID().toString());
            var absent = new JsonObject(wrong.encode()).put("userName", "absent-account");

            Response present = post(controller::login, "/login", wrong);
            Response missing = post(controller::login, "/login", absent);

            assertEquals(401, present.status());
            assertEquals(present, missing);
            var body = new JsonObject(present.body());
            assertEquals("authentication failed", body.getString("cause"));
            assertFalse(body.getBoolean("twoFAEnabled"));
        });
    }

    @Test
    void logoutExplainsWhenServerSideRevocationIsDisabled() throws Exception {
        withAuth((auth, controller, repository) -> {
            var response = post(controller::logout, "/logout",
                    new JsonObject().put("token", "client-discarded-token"));
            assertEquals(501, response.status());
            assertTrue(response.body().contains("manageTokens=true"));
            assertEquals(400, post(controller::logout, "/logout", new JsonObject()).status());
        });
    }

    private static void withAuth(Scenario test) throws Exception {
        var config = AppRookConfig.defaultConfig();
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        var auth = new AuthApplication("auth-regression", config);
        auth.setLangProvider(new MemoryLangProvider(Locale.ENGLISH));
        var repository = new UserRepository() {
            @Override public void initUsers() { setUsers(List.of()); }
        };
        var options = AuthOptions.secretAuothOptions(UUID.randomUUID().toString(), Algorithms.HS256, false, 0);
        try {
            auth.setAuthOptions(options);
            auth.setAuthProvider(AbstractJWTAuthProvider.create(auth, options, repository));
            auth.setUserRepository(repository);
            var controller = new ControllerAuth();
            controller.setWiApplication(auth);
            test.run(auth, controller, repository);
        } finally {
            auth.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).get(5, TimeUnit.SECONDS);
            auth.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).get(5, TimeUnit.SECONDS);
        }
    }

    private static Response post(Consumer<HttpRoutingContext> handler, String path, JsonObject body) {
        var channel = new EmbeddedChannel(new ChannelInboundHandlerAdapter());
        var request = new HttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, path, true);
        request.setChannelContext(channel.pipeline().firstContext());
        request.setBody(Buffer.buffer(body.encode()));
        try {
            handler.accept(new HttpRoutingContext(null, request, List.of(), null, 0));
            channel.runPendingTasks();
            FullHttpResponse response = channel.readOutbound();
            assertNotNull(response);
            try {
                return new Response(response.status().code(), response.content().toString(CharsetUtil.UTF_8));
            } finally {
                response.release();
            }
        } finally {
            request.getBody().release();
            channel.finishAndReleaseAll();
        }
    }

    private record Response(int status, String body) {}

    @FunctionalInterface
    private interface Scenario {
        void run(AuthApplication auth, ControllerAuth controller, UserRepository repository);
    }
}
