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
import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import org.junit.jupiter.api.Test;

import javax.naming.OperationNotSupportedException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UpdateTokenClaimTest {
    private static final String TEST_SECRET = "local-test-signing-key";
    private static final String TOKEN_ID = "language-test";
    private final LocalTokenCache cache = new LocalTokenCache();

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

    private JWTAuthProviderImpl provider(boolean manageTokens) throws Exception {
        var options = AuthOptions.secretAuothOptions(TEST_SECRET, Algorithms.HS256, manageTokens, 0);
        var provider = AbstractJWTAuthProvider.create(null, options);
        provider.setActiveTokens(cache);
        return provider;
    }

    private static String signedToken() {
        var claim = new JsonObject().put("userLang", "en").put("otpToken", false);
        return JWT.create().withHeader(Map.of("id", TOKEN_ID))
                .withClaim("claim", claim.encode()).sign(Algorithm.HMAC256(TEST_SECRET));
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
