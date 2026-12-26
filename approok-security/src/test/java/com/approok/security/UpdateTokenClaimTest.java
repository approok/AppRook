package com.approok.security;

import com.approok.cache.QueueCache;
import com.approok.cache.QueueEntry;
import com.approok.cache.query.eval.CacheQueryEvaluator;
import com.approok.cache.query.eval.EvalResult;
import com.approok.cache.query.expr.CacheQuery;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonObject;
import com.approok.security.type.Algorithms;
import com.approok.security.type.TokenStatus;
import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.exceptions.InvalidClaimException;
import org.junit.jupiter.api.Test;

import javax.naming.OperationNotSupportedException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UpdateTokenClaimTest {
    private static final String TEST_SECRET = "local-test-signing-key";
    private static final String TOKEN_ID = "language-test";
    private static final String ISSUER = "urn:test:issuer";
    private static final String AUDIENCE = "urn:test:audience";
    private final LocalTokenCache cache = new LocalTokenCache();

    @Test
    void cutoverRequiresAnExplicitBooleanAndDoesNotChangeIssuanceDefaults() {
        assertFalse(AuthOptions.of(new JsonObject()).isRejectTokensWithoutExpiry());
        assertFalse(AuthOptions.of(new JsonObject().put("rejectTokensWithoutExpiry", false)).isRejectTokensWithoutExpiry());
        for (var value : List.of("true", 1, "false")) {
            assertThrows(IllegalArgumentException.class,
                    () -> AuthOptions.of(new JsonObject().put("rejectTokensWithoutExpiry", value)));
        }
        assertThrows(IllegalArgumentException.class,
                () -> AuthOptions.of(new JsonObject("{\"rejectTokensWithoutExpiry\":null}")));
        var options = AuthOptions.of(new JsonObject().put("rejectTokensWithoutExpiry", true));
        assertTrue(options.isRejectTokensWithoutExpiry());
        assertFalse(options.isManageTokens());
        assertEquals(1, options.getTokenLifeTime());
        assertThrows(IllegalArgumentException.class, () -> options.setRejectTokensWithoutExpiry(false));
    }

    @Test
    void strictProviderRejectsUndatedTokensBeforeCacheAccessWithOrWithoutManagement() throws Exception {
        for (boolean managed : List.of(false, true)) {
            var provider = provider(managed);
            provider.getAuthOptions().setExpectedIssuer(ISSUER);
            provider.getAuthOptions().setExpectedAudience(AUDIENCE);
            provider.getAuthOptions().setRejectTokensWithoutExpiry(true);
            String legacy = signedToken(ISSUER, AUDIENCE);
            int before = cache.queries;
            var rejected = verify(provider, legacy);
            assertFalse(rejected.isValid());
            assertEquals(InvalidClaimException.class, rejected.getExceptionType());
            assertFalse(updateLanguage(provider, legacy).isValid());
            var logout = new ArrayList<AsyncResult<Void>>();
            provider.revokeToken(legacy, logout::add);
            assertEquals(1, logout.size());
            assertTrue(logout.getFirst().failed());
            if (managed) assertTrue(logout.getFirst().cause() instanceof InvalidClaimException);
            else assertTrue(logout.getFirst().cause() instanceof OperationNotSupportedException);
            assertEquals(before, cache.queries);
            assertTrue(cache.store().isEmpty());
            var fresh = issue(provider, null).result();
            assertTrue(verify(provider, fresh.getToken()).isValid());
            assertEquals(managed, updateLanguage(provider, fresh.getToken()).isValid());
            assertThrows(IllegalArgumentException.class, () -> provider.setAuthOptions(new AuthOptions()));
            assertFalse(verify(provider, legacy).isValid());
        }
    }

    @Test
    void strictVerificationKeepsSignatureAlgorithmIssuerAndAudienceChecks() throws Exception {
        var verifier = provider(false);
        verifier.getAuthOptions().setRejectTokensWithoutExpiry(true);
        verifier.getAuthOptions().setExpectedIssuer(ISSUER);
        verifier.getAuthOptions().setExpectedAudience(AUDIENCE);
        String current = issue(verifier, null).result().getToken();
        assertTrue(verify(verifier, current).isValid());
        var differentAlgorithm = AuthOptions.secretAuothOptions(TEST_SECRET, Algorithms.HS384);
        differentAlgorithm.setRejectTokensWithoutExpiry(true);
        var independent = AuthOptions.secretAuothOptions(java.util.UUID.randomUUID().toString(), Algorithms.HS256);
        independent.setRejectTokensWithoutExpiry(true);
        assertEquals(com.auth0.jwt.exceptions.AlgorithmMismatchException.class,
                verify(AbstractJWTAuthProvider.create(null, differentAlgorithm), current).getExceptionType());
        assertEquals(com.auth0.jwt.exceptions.SignatureVerificationException.class,
                verify(AbstractJWTAuthProvider.create(null, independent), current).getExceptionType());
        var issuer = provider(false);
        issuer.getAuthOptions().setExpectedAudience(AUDIENCE);
        assertFalse(verify(verifier, issue(issuer, "urn:test:other").result().getToken()).isValid());
        issuer.getAuthOptions().setExpectedAudience("urn:test:other");
        assertFalse(verify(verifier, issue(issuer, ISSUER).result().getToken()).isValid());
        var issued = new ArrayList<AsyncResult<Token>>();
        verifier.generateToken(new JsonObject().put("otpToken", false), ISSUER, null, null, issued::add);
        assertEquals(1, issued.size());
        assertTrue(issued.getFirst().failed());
    }

    @Test
    void mixedValidatorsKeepLegacyRevocationsAndSwitchIndependently() throws Exception {
        var transitioning = provider(true);
        var compatible = provider(true);
        String legacy = signedToken();
        assertTrue(verify(compatible, legacy).isValid());
        assertTrue(updateLanguage(transitioning, legacy).isValid());
        transitioning.getAuthOptions().setRejectTokensWithoutExpiry(true);
        assertFalse(verify(transitioning, legacy).isValid());
        assertFalse(updateLanguage(transitioning, legacy).isValid());
        assertTrue(verify(compatible, legacy).isValid());
        var revoked = new ArrayList<AsyncResult<Void>>();
        compatible.revokeToken(legacy, revoked::add);
        assertTrue(revoked.getFirst().succeeded());
        var marker = cache.getValue("revoked:" + TOKEN_ID);
        assertNotNull(marker);
        assertFalse(verify(compatible, legacy).isValid());
        assertFalse(updateLanguage(compatible, legacy).isValid());
        compatible.getAuthOptions().setRejectTokensWithoutExpiry(true);
        for (var reader : List.of(transitioning, compatible)) {
            assertFalse(verify(reader, legacy).isValid());
            assertTrue(verify(reader, issue(reader, null).result().getToken()).isValid());
        }
        assertSame(marker, cache.getValue("revoked:" + TOKEN_ID));
    }

    @Test
    void pendingValidationAndClaimUpdateRespectCutoverBeforeCacheReply() throws Exception {
        var provider = provider(true);
        var waiting = new ArrayList<Runnable>();
        provider.setActiveTokens(new LocalTokenCache() {
            @Override
            public void query(CacheQuery query, Handler<AsyncResult<EvalResult<QueueEntry<Token.Meta>>>> handler) {
                waiting.add(() -> super.query(query, handler));
            }
        });
        var results = new ArrayList<AsyncResult<Token>>();
        provider.verifyToken(signedToken(), results::add);
        provider.updateTokenClaim(signedToken(), new JsonObject().put("userLang", "tr"), null, null, results::add);
        assertEquals(2, waiting.size());
        provider.getAuthOptions().setRejectTokensWithoutExpiry(true);
        waiting.forEach(Runnable::run);
        assertEquals(2, results.size());
        for (var result : results) {
            assertTrue(result.succeeded());
            assertFalse(result.result().isValid());
        }
        assertTrue(provider.getActiveTokens().store().isEmpty());
    }

    @Test
    void disabledManagementRejectsUpdateBeforeVerificationOrCacheQuery() throws Exception {
        var provider = provider(false);

        for (String token : List.of(signedToken(), "")) {
            Token result = updateLanguage(provider, token);
            assertFalse(result.isValid());
            assertEquals(OperationNotSupportedException.class, result.getExceptionType());
            assertTrue(result.getExceptionMessage().contains("manageTokens"));
        }
        assertEquals(0, cache.queries);
    }

    @Test
    void managedUpdateChangesLanguageInClaimAndMatchingCacheEntry() throws Exception {
        var provider = provider(true);
        var metadata = new Token.Meta();
        metadata.setId(TOKEN_ID);
        metadata.setUserLang("en");
        cache.store().put(TOKEN_ID, QueueEntry.create(1, metadata));

        Token result = updateLanguage(provider, signedToken());

        assertTrue(result.isValid());
        assertEquals("tr", result.getClaimAsJsonObject().getString("userLang"));
        assertEquals("tr", cache.getValue(TOKEN_ID).getUserLang());
        assertEquals(1, cache.queries);
    }

    @Test
    void managedQueryFailureReturnsInvalidTokenWithCacheDiagnostic() throws Exception {
        var provider = provider(true);
        cache.queryFailure = new IllegalStateException("token cache unavailable");

        Token result = updateLanguage(provider, signedToken());

        assertFalse(result.isValid());
        assertEquals(cache.queryFailure.getClass(), result.getExceptionType());
        assertEquals(cache.queryFailure.getMessage(), result.getExceptionMessage());
        assertEquals(1, cache.queries);
    }

    @Test
    void unconfiguredProviderStillAcceptsAndIssuesTokensWithoutIssuerOrAudience() throws Exception {
        var provider = provider(false);
        assertTrue(verify(provider, signedToken()).isValid());
        var token = JWT.decode(issue(provider, null).result().getToken());
        assertNull(token.getIssuer());
        assertNotNull(token.getExpiresAt());
        assertFalse(token.getClaims().containsKey("aud"));
        assertEquals("wilabsAuth", JWT.decode(issue(provider, "wilabsAuth").result().getToken()).getIssuer());
    }

    @Test
    void configuredProviderUsesIssuerAndAudienceForIssuance() throws Exception {
        var provider = provider(false);
        provider.getAuthOptions().setExpectedIssuer(ISSUER);
        provider.getAuthOptions().setExpectedAudience(AUDIENCE);
        var issued = issue(provider, null);
        assertTrue(issued.succeeded());
        assertEquals(ISSUER, issued.result().getIssuer());
        var token = JWT.decode(issued.result().getToken());
        assertEquals(ISSUER, token.getIssuer());
        assertEquals(List.of(AUDIENCE), token.getAudience());
        assertTrue(verify(provider, issued.result().getToken()).isValid());
        assertTrue(issue(provider, "urn:test:another-issuer").failed());
    }

    @Test
    void configuredChecksRejectMissingAndMismatchedClaimsBeforeManagedCacheAccess() throws Exception {
        var provider = provider(true);
        provider.getAuthOptions().setExpectedIssuer(ISSUER);
        provider.getAuthOptions().setExpectedAudience(AUDIENCE);
        for (String token : List.of(signedToken(null, AUDIENCE), signedToken(ISSUER),
                signedToken("urn:test:another-issuer", AUDIENCE), signedToken(ISSUER, "urn:test:another-audience"))) {
            assertFalse(verify(provider, token).isValid());
            assertFalse(updateLanguage(provider, token).isValid());
        }
        assertEquals(0, cache.queries);
        var metadata = new Token.Meta();
        metadata.setId(TOKEN_ID);
        metadata.setStatus(TokenStatus.USED);
        cache.store().put(TOKEN_ID, QueueEntry.create(1, metadata));
        String matching = signedToken(ISSUER, "urn:test:another-audience", AUDIENCE);
        Token verified = verify(provider, matching);
        assertTrue(verified.isValid(), verified::getExceptionMessage);
        Token updated = updateLanguage(provider, matching);
        assertTrue(updated.isValid(), updated::getExceptionMessage);
        assertEquals(2, cache.queries);
    }

    @Test
    void optionalClaimsAreReadFromJsonAndWhitespaceValuesAreRejected() {
        var options = AuthOptions.of(new JsonObject().put("expectedIssuer", ISSUER).put("expectedAudience", AUDIENCE));
        assertEquals(ISSUER, options.getExpectedIssuer());
        assertEquals(AUDIENCE, options.getExpectedAudience());
        assertThrows(IllegalArgumentException.class, () -> options.setExpectedIssuer(" "));
        assertThrows(IllegalArgumentException.class, () -> options.setExpectedAudience(""));
    }

    @Test
    void issuanceRequiresExpiryBeforeSigningOrWritingManagedState() throws Exception {
        var provider = provider(true);
        var results = new ArrayList<AsyncResult<Token>>();
        provider.generateToken(new JsonObject().put("otpToken", false), ISSUER, null, null, results::add);
        assertEquals(1, results.size());
        assertTrue(results.getFirst().failed());
        assertTrue(cache.store().isEmpty());
    }

    @Test
    void explicitRevocationIsObservedByAnotherProviderAndSurvivesMetadataWrites() throws Exception {
        var provider = provider(true);
        var other = provider(true);
        var issued = issue(provider, ISSUER).result();
        assertTrue(verify(other, issued.getToken()).isValid());
        var results = new ArrayList<AsyncResult<Void>>();
        provider.revokeToken(issued.getToken(), results::add);
        assertEquals(1, results.size());
        assertTrue(results.getFirst().succeeded());
        cache.put(issued.getId(), QueueEntry.create(2, issued.getMeta()));
        assertFalse(verify(other, issued.getToken()).isValid());
        assertFalse(updateLanguage(other, issued.getToken()).isValid());
        provider.revokeToken(issued.getToken(), results::add);
        assertTrue(results.get(1).succeeded());
    }

    @Test
    void statelessRevocationIsExplicitAndLeavesSignedTokenUsableUntilExpiry() throws Exception {
        var provider = provider(false);
        String issued = issue(provider, ISSUER).result().getToken();
        var results = new ArrayList<AsyncResult<Void>>();
        provider.revokeToken(issued, results::add);
        assertEquals(1, results.size());
        assertTrue(results.getFirst().cause() instanceof OperationNotSupportedException);
        assertTrue(verify(provider, issued).isValid());
        assertTrue(cache.store().isEmpty());
    }

    private JWTAuthProviderImpl provider(boolean manageTokens) throws Exception {
        var options = AuthOptions.secretAuothOptions(TEST_SECRET, Algorithms.HS256, manageTokens, 0);
        var provider = AbstractJWTAuthProvider.create(null, options);
        provider.setActiveTokens(cache);
        return provider;
    }

    private static String signedToken() {
        return signedToken(null);
    }

    private static String signedToken(String issuer, String... audiences) {
        var claim = new JsonObject().put("userLang", "en").put("otpToken", false);
        var builder = JWT.create().withHeader(Map.of("id", TOKEN_ID)).withClaim("claim", claim.encode());
        if (issuer != null) builder.withIssuer(issuer);
        if (audiences.length > 0) builder.withAudience(audiences);
        return builder.sign(Algorithm.HMAC256(TEST_SECRET));
    }

    private static AsyncResult<Token> issue(JWTAuthProviderImpl provider, String issuer) {
        var completions = new ArrayList<AsyncResult<Token>>();
        provider.generateToken(new JsonObject().put("otpToken", false), issuer, Instant.now().plusSeconds(60), null, completions::add);
        assertEquals(1, completions.size());
        return completions.getFirst();
    }

    private static Token verify(JWTAuthProviderImpl provider, String token) {
        var completions = new ArrayList<AsyncResult<Token>>();
        provider.verifyToken(token, completions::add);
        assertEquals(1, completions.size());
        assertTrue(completions.getFirst().succeeded());
        return completions.getFirst().result();
    }

    private static Token updateLanguage(JWTAuthProviderImpl provider, String token) {
        var completions = new ArrayList<AsyncResult<Token>>();
        provider.updateTokenClaim(token, new JsonObject().put("userLang", "tr"), null, null, completions::add);
        assertEquals(1, completions.size(), "updateTokenClaim must complete the handler exactly once");
        var completion = completions.getFirst();
        assertTrue(completion.succeeded());
        return completion.result();
    }

    private static class LocalTokenCache extends QueueCache<Token.Meta> {
        private int queries;
        private RuntimeException queryFailure;

        LocalTokenCache() {
            super(null, null);
        }

        @Override
        public synchronized Future<QueueEntry<Token.Meta>> put(Object key, QueueEntry<Token.Meta> value) {
            store().put(key, value);
            return Future.succeededFuture(value);
        }

        @Override
        public void query(CacheQuery query, Handler<AsyncResult<EvalResult<QueueEntry<Token.Meta>>>> handler) {
            queries++;
            if (queryFailure != null) {
                handler.handle(Future.failedFuture(queryFailure));
                return;
            }
            var evaluator = CacheQueryEvaluator.<QueueEntry<Token.Meta>>newInstance();
            handler.handle(Future.succeededFuture(evaluator.evaluate(store(), query)));
        }
    }
}
