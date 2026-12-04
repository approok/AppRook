package com.approok.examples.auth;

import java.io.IOException;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import com.approok.auth.AuthApplication;
import com.approok.core.async.Future;
import com.approok.core.buffer.Buffer;
import com.approok.core.json.JsonDecodeException;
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
import com.approok.security.type.AuthorityType;
import com.approok.security.user.UserRepository;
import com.approok.web.HttpUtil;
import com.approok.web.config.HttpClientConfig;
import com.approok.web.config.HttpServerConfig;
import com.approok.web.http.DefaultHttpResponseBodyHandler;
import com.approok.web.http.HttpRoutingContext;
import com.approok.web.http.client.HttpClient;
import com.approok.web.http.client.HttpClientRequest;

import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;

/** Logs in to an AppRook auth service and verifies role-protected REST access over HTTPS. */
public final class AuthExampleLauncher {
    private static final String CONFIG = "/examples/auth/auth.json";
    private static final String HOST = "127.0.0.1";
    private static final String ROOT_PATH = "/auth";
    private static final String LOGIN_PATH = ROOT_PATH + "/login";
    private static final String PROFILE_ROUTE = "/profile";
    private static final String PROFILE_PATH = ROOT_PATH + PROFILE_ROUTE;
    private static final String USER_NAME = "developer";
    private static final String PROFILE_ROLE = "PROFILE_READER";

    private AuthExampleLauncher() {
    }

    /**
     * Generates disposable credentials and key material, signs in to AppRook, and checks that
     * the protected profile is accessible with the issued bearer token.
     *
     * @param args empty to use the bundled settings, or {@code -c --f <path>} for a JSON file
     * @throws Exception if startup, a request check, or cleanup fails
     */
    public static void main(String[] args) throws Exception {
        JsonObject settings = ExampleSupport.readConfig(CONFIG, args);
        int port = settings.getInteger("port", 0);
        int tokenLifetime = settings.getInteger("tokenLifetimeMinutes", 5);
        if (port < 0 || port > 65535 || tokenLifetime < 1) {
            throw new IllegalArgumentException("Set port between 0 and 65535 and tokenLifetimeMinutes to a positive integer");
        }

        String password = UUID.randomUUID().toString();
        try (LoopbackTls tls = LoopbackTls.create()) {
            var keyStore = tls.serverConfig();
            var auth = AuthOptions.keyStoreAuthOptions(keyStore, Algorithms.RS256, false, 0);
            auth.setTokenLifeTime(tokenLifetime);
            auth.setTokenLifeTimeUnit(ChronoUnit.MINUTES);
            var otp = new OTPConfig();
            otp.setMode(AdditionalSecureLoginMode.DISABLED);
            auth.setOtpConfig(otp);

            var endpoint = HttpServerConfig.of(HOST, port, ROOT_PATH);
            endpoint.setSsl(true);
            endpoint.setSslConfiguration(keyStore);
            endpoint.setWorkerThreads(1);
            endpoint.getHttpSecurityConfig().setAuthType(AuthType.TOKEN);
            endpoint.getHttpSecurityConfig().setAuthTokenValidationAnnounceAddress(auth.getTokenValidationAddress());

            var app = new ProfileApplication(ExampleUsers.singleUser(USER_NAME, password, PROFILE_ROLE));
            var cipher = CipherOptions.defaultCipherOptions();
            cipher.setAllowAPIAccess(false);
            app.setCipherOptions(cipher);
            app.setAuthOptions(auth);
            app.setEndPointConfig(endpoint);
            try (AutoCloseable shutdown = () -> stop(app)) {
                ExampleSupport.deploy(app);
                checkLoginAndProfile(app, tls, endpoint.getPort(), password);
            }
        }
        System.out.println("Auth example verified");
    }

    private static void checkLoginAndProfile(AuthApplication app, LoopbackTls tls, int port, String password)
            throws Exception {
        var config = new HttpClientConfig();
        config.setConnectTimeout(3_000);
        config.setResponseTimeout(5_000);
        tls.configureClient(config);
        // Keep response callbacks on one event loop so the body handler is installed in time.
        var client = new HttpClient(app, config, app.getWorkerEventLoopGroup());
        try {
            send(client, client.get(port, HOST, PROFILE_PATH), HttpResponseStatus.UNAUTHORIZED);
            System.out.println("GET /auth/profile without a token -> 401 Unauthorized");

            var credentials = new JsonObject().put("userName", USER_NAME).put("password", password);
            String loginBody = send(client, client.post(port, HOST, LOGIN_PATH, credentials), HttpResponseStatus.OK);
            String token = readLoginToken(loginBody);
            System.out.println("POST /auth/login -> 200 OK, received an RS256 JWT");

            var profileRequest = client.get(port, HOST, PROFILE_PATH);
            profileRequest.headers().set(HttpHeaderNames.AUTHORIZATION, "Bearer " + token);
            var profile = new JsonObject(send(client, profileRequest, HttpResponseStatus.OK));
            if (!USER_NAME.equals(profile.getString("userName"))) {
                throw new IllegalStateException("The profile did not match the authenticated user");
            }
            System.out.println("GET /auth/profile with a bearer token -> 200 OK, verified the profile identity");
        } finally {
            client.close();
        }
    }

    private static String readLoginToken(String body) {
        try {
            var login = new JsonObject(body);
            String token = login.getString("token");
            if (!"succeeded".equals(login.getString("status")) || token == null || token.isBlank()) {
                throw new IllegalStateException("Login did not return a token with success status");
            }
            return token;
        } catch (JsonDecodeException invalid) {
            throw new IllegalStateException("Login did not return a valid JSON object");
        }
    }

    private static String send(HttpClient client, HttpClientRequest request, HttpResponseStatus expected) throws Exception {
        request.headers().set(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE);
        return ExampleSupport.<String>await(done -> client.getEventLoopGroup().execute(() ->
                request.go().onComplete(received -> {
                    if (received.failed()) {
                        done.handle(Future.failedFuture(received.cause()));
                        return;
                    }
                    var response = received.result();
                    response.bodyHandler(new DefaultHttpResponseBodyHandler() {
                        @Override
                        public void handle(Buffer body) {
                            try {
                                if (response.status().code() == expected.code()) {
                                    done.handle(Future.succeededFuture(body.toString()));
                                } else {
                                    done.handle(Future.failedFuture(request.method() + " " + request.uri()
                                            + " returned " + response.status() + ", expected " + expected));
                                }
                            } finally {
                                body.release();
                            }
                        }
                    });
                })));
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

    /**
     * Installs the example profile endpoints used in the authentication flow.
     */
    private static final class ProfileApplication extends AuthApplication {
        private static final long serialVersionUID = 1L;
        private final UserRepository users;

        private ProfileApplication(UserRepository users) {
            super("auth-example", ExampleSupport.appRookConfig());
            this.users = users;
            setLangProvider(new MemoryLangProvider(Locale.ENGLISH));
        }

        @Override
        public UserRepository getUserRepository() {
            // AuthApplication reads this repository when it initializes the provider.
            return users;
        }

        @Override
        protected void configureRoutes() throws IOException {
            super.configureRoutes();
            getRouter().route(HttpMethod.GET, PROFILE_ROUTE)
                    .setAuthorities(AuthorityType.ROLE.value + ":" + PROFILE_ROLE)
                    .handler(ProfileApplication::profile);
        }

        private static void profile(HttpRoutingContext context) {
            JsonObject auth = (JsonObject) context.data().get("auth");
            String userName = auth.getJsonObject("claim").getString("userName");
            HttpUtil.endResponse(context.response(), HttpResponseStatus.OK, new JsonObject().put("userName", userName));
        }
    }
}
