package com.approok.examples.auth;

import com.approok.auth.AuthApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.lang.MemoryLangProvider;
import com.approok.core.type.AuthType;
import com.approok.examples.support.ExampleSupport;
import com.approok.examples.support.ExampleUsers;
import com.approok.examples.support.LoopbackTls;
import com.approok.security.AuthOptions;
import com.approok.security.CipherOptions;
import com.approok.security.OTPConfig;
import com.approok.security.type.AdditionalSecureLoginMode;
import com.approok.security.type.Algorithms;
import com.approok.security.user.UserRepository;
import com.approok.web.config.HttpServerConfig;
import com.auth0.jwt.JWT;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthConfigurationIntegrationTest {
    @Test
    void configuresGeneralJwtAndCipherOnAuthApp() throws Exception {
        try (var tls = LoopbackTls.create()) {
            var auth = AuthOptions.of(new JsonObject("""
                    {"algoritmName":"RS256","expectedIssuer":"urn:test:auth-app","expectedAudience":"urn:test:web"}
                    """));
            auth.setSslConfig(tls.serverConfig());
            var otp = new OTPConfig();
            otp.setMode(AdditionalSecureLoginMode.DISABLED);
            auth.setOtpConfig(otp);
            var endpoint = HttpServerConfig.of("127.0.0.1", 0, "/auth");
            endpoint.setSsl(true);
            endpoint.setSslConfiguration(tls.serverConfig());
            endpoint.setWorkerThreads(1);
            endpoint.getHttpSecurityConfig().setAuthType(AuthType.TOKEN);
            endpoint.getHttpSecurityConfig().setAuthTokenValidationAnnounceAddress(auth.getTokenValidationAddress());
            String password = UUID.randomUUID().toString();
            var users = ExampleUsers.singleUser("integration-user", password, "TEST_READER");
            var app = new AuthApplication("auth-config-test", ExampleSupport.appRookConfig()) {
                @Override
                public UserRepository getUserRepository() {
                    return users;
                }
            };
            app.setLangProvider(new MemoryLangProvider(Locale.ENGLISH));
            app.setAuthOptions(auth);
            app.setCipherOptions(CipherOptions.of(new JsonObject("""
                    {"algorithm":"RSA","transformation":"RSA/ECB/OAEPWithSHA-256AndMGF1Padding",
                    "useConfiguredTransformation":true}
                    """)));
            app.setEndPointConfig(endpoint);
            try (AutoCloseable runtime = () -> stop(app);
                    var client = HttpClient.newBuilder().sslContext(tls.clientContext())
                            .connectTimeout(Duration.ofSeconds(5)).build()) {
                ExampleSupport.deploy(app);
                var body = new JsonObject().put("userName", "integration-user").put("password", password).encode();
                var request = HttpRequest.newBuilder(URI.create("https://127.0.0.1:" + endpoint.getPort() + "/auth/login"))
                        .timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build();
                var response = client.send(request, HttpResponse.BodyHandlers.ofString());
                assertEquals(200, response.statusCode());
                var login = new JsonObject(response.body());
                assertEquals("succeeded", login.getString("status"));
                var token = JWT.decode(login.getString("token"));
                assertEquals("urn:test:auth-app", token.getIssuer());
                assertEquals(List.of("urn:test:web"), token.getAudience());

                var cipher = app.getCipher();
                byte[] plaintext = "AuthApp cipher fixture".getBytes(StandardCharsets.UTF_8);
                byte[] ciphertext = cipher.encryptWithCertificate(plaintext);
                assertNotNull(ciphertext);
                var independent = javax.crypto.Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
                independent.init(javax.crypto.Cipher.DECRYPT_MODE, cipher.getPrivateKey());
                assertArrayEquals(plaintext, independent.doFinal(ciphertext));
                assertArrayEquals(plaintext, cipher.decryptWithCertificate(ciphertext));

                assertFailedReloadKeepsTheActivePair(app, token.getToken(), plaintext, ciphertext);
                var updatedSettings = new JsonObject(Json.encode(auth)).put("expectedIssuer", "urn:test:reloaded");
                var currentEndpoint = new JsonObject(Json.encode(endpoint));
                var currentServer = app.webServer();
                var changedEndpoint = authUpdate(updatedSettings)
                        .put("endPointConfiguration", new JsonObject(currentEndpoint.encode()).put("port", 0));
                var rejected = assertThrows(ExecutionException.class, () -> reload(app, changedEndpoint));
                assertInstanceOf(UnsupportedOperationException.class, rejected.getCause());
                assertSame(auth, app.getAuthOptions());
                assertSame(cipher, app.getCipher());
                assertTokenAccepted(app, auth.getTokenValidationAddress(), token.getToken());

                var unchangedEndpoint = authUpdate(updatedSettings).put("endPointConfiguration", currentEndpoint);
                assertTrue(reload(app, unchangedEndpoint));
                assertSame(currentServer, app.webServer());
                var nextLogin = client.send(request, HttpResponse.BodyHandlers.ofString());
                assertEquals(200, nextLogin.statusCode());
                var nextToken = JWT.decode(new JsonObject(nextLogin.body()).getString("token"));
                assertEquals("urn:test:reloaded", nextToken.getIssuer());
                assertTokenAccepted(app, auth.getTokenValidationAddress(), nextToken.getToken());
                assertArrayEquals(plaintext, app.getCipher().decryptWithCertificate(ciphertext));
            }
        }
    }

    private static void assertFailedReloadKeepsTheActivePair(AuthApplication app, String token, byte[] plaintext,
            byte[] ciphertext) throws Exception {
        var auth = app.getAuthOptions();
        var provider = app.getAuthProvider();
        var cipher = app.getCipher();
        var consumers = app.eventBus().getLocalConsumers();
        var originalConsumer = consumers.getByTopic(auth.getTokenValidationAddress());
        assertNotNull(originalConsumer);
        assertTokenAccepted(app, auth.getTokenValidationAddress(), token);

        String unusedAddress = "test.invalid-cipher-reload";
        var replacement = AuthOptions.secretAuothOptions(UUID.randomUUID().toString(), Algorithms.HS256);
        replacement.setExpectedIssuer("urn:test:replacement");
        replacement.setTokenValidationAddress(unusedAddress);
        var replacementJson = new JsonObject(Json.encode(replacement));
        assertEquals(1, AuthOptions.of(replacementJson).getProviderType());
        var failure = assertThrows(ExecutionException.class, () -> reload(app, authUpdate(replacementJson)));
        assertInstanceOf(NullPointerException.class, failure.getCause());
        assertTrue(failure.getCause().getMessage().contains("AuthOptions SslConfig"));

        assertSame(auth, app.getAuthOptions());
        assertSame(provider, app.getAuthProvider());
        assertSame(cipher, app.getCipher());
        assertSame(originalConsumer, consumers.getByTopic(auth.getTokenValidationAddress()));
        assertFalse(consumers.containTopic(unusedAddress));
        assertArrayEquals(plaintext, app.getCipher().decryptWithCertificate(ciphertext));
        assertTokenAccepted(app, auth.getTokenValidationAddress(), token);
    }

    private static JsonObject authUpdate(JsonObject settings) {
        return new JsonObject().put("auth", new JsonObject().put("authOptions", settings));
    }

    private static boolean reload(AuthApplication app, JsonObject update) throws Exception {
        return ExampleSupport.<Boolean>await(done -> app.runOnContext(ignored -> {
            var callbacks = new ArrayList<AsyncResult<Boolean>>();
            app.runConfiguration(update, callbacks::add);
            if (callbacks.size() == 1) {
                done.handle(callbacks.getFirst());
            } else {
                done.handle(Future.failedFuture("Expected one auth reload callback, got " + callbacks.size()));
            }
        }));
    }

    private static void assertTokenAccepted(AuthApplication app, String address, String jwt) throws Exception {
        var response = new CompletableFuture<EventBusMessage>();
        app.eventBus().request(address, new JsonObject().put("token", jwt).put("path", "/auth/check"), response::complete);
        assertTrue(response.get(5, TimeUnit.SECONDS).succeeded());
    }

    @Test
    void rejectsInvalidExplicitCipherBeforeBindingAuthApp() throws Exception {
        try (var tls = LoopbackTls.create()) {
            var app = new AuthApplication("invalid-cipher-config-test", ExampleSupport.appRookConfig());
            app.setEndPointConfig(HttpServerConfig.of("127.0.0.1", 0, "/auth"));
            app.setAuthOptions(AuthOptions.keyStoreAuthOptions(tls.serverConfig(), Algorithms.RS256, false, 0));
            app.setCipherOptions(CipherOptions.of(new JsonObject("""
                    {"algorithm":"RSA","transformation":"RSA/ECB/NoPadding","useConfiguredTransformation":true}
                    """)));
            try (AutoCloseable runtime = () -> stop(app)) {
                var failure = assertThrows(ExecutionException.class, () -> ExampleSupport.deploy(app));
                assertInstanceOf(IllegalArgumentException.class, failure.getCause());
                assertNull(app.webServer());
                assertNull(app.getCipher());
            }
        }
    }

    private static void stop(AuthApplication app) throws Exception {
        try {
            if (app.webServer() != null) {
                var server = app.webServer();
                ExampleSupport.await(server.stopGracefully());
                server.getWorkerGroup().terminationFuture().get(10, TimeUnit.SECONDS);
            }
        } finally {
            ExampleSupport.shutdown(app);
        }
    }
}
