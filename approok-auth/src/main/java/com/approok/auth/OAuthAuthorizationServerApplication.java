package com.approok.auth;

import static io.netty.handler.codec.http.HttpHeaderNames.AUTHORIZATION;
import static io.netty.handler.codec.http.HttpHeaderNames.CACHE_CONTROL;
import static io.netty.handler.codec.http.HttpHeaderNames.PRAGMA;
import static io.netty.handler.codec.http.HttpHeaderNames.WWW_AUTHENTICATE;
import static io.netty.handler.codec.http.HttpResponseStatus.BAD_REQUEST;
import static io.netty.handler.codec.http.HttpResponseStatus.INTERNAL_SERVER_ERROR;
import static io.netty.handler.codec.http.HttpResponseStatus.OK;
import static io.netty.handler.codec.http.HttpResponseStatus.SERVICE_UNAVAILABLE;
import static io.netty.handler.codec.http.HttpResponseStatus.UNAUTHORIZED;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import com.approok.core.app.AppRookConfig;
import com.approok.core.app.WiLabsConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.type.NodeType;
import com.approok.security.OAuthAccessTokens;
import com.approok.web.HttpUtil;
import com.approok.web.app.RestAPIApplication;
import com.approok.web.http.HttpRoutingContext;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;

/** Configured OAuth 2.0 authorization server for Client Credentials and Authorization Code with PKCE. */
public final class OAuthAuthorizationServerApplication extends RestAPIApplication {
    private static final long serialVersionUID = 1L;
    private static final String CLIENT_CREDENTIALS = "client_credentials";
    private static final String TOKEN_PATH = "/oauth2/token";
    private static final String JWKS_PATH = "/oauth2/jwks";
    private static final long LIFETIME_SECONDS = 300;
    private static final int MAX_TOKEN_REQUEST_LENGTH = 8192;
    private static final int SIGNING_PARALLELISM = Math.clamp(Runtime.getRuntime().availableProcessors() / 2, 1, 4);

    private final transient ThreadPoolExecutor signingWorkers;
    /**
     * The authorization server settings supplied at deployment.
     */
    private JsonObject configuration;

    /**
     * Creates the runtime. Configure its HTTPS endpoint and issuer before deploying it.
     *
     * @param name the name of the resource
     * @param config the configuration to apply
     */
    public OAuthAuthorizationServerApplication(String name, AppRookConfig config) {
        this(name, AppRookConfig.toLegacy(config));
    }

    /**
     * Creates the application with legacy runtime settings.
     *
     * @param name application name
     * @param config runtime settings
     * @deprecated use {@link #OAuthAuthorizationServerApplication(String, AppRookConfig)}
     */
    @Deprecated
    public OAuthAuthorizationServerApplication(String name, WiLabsConfig config) {
        this(name, config, new ThreadPoolExecutor(SIGNING_PARALLELISM, SIGNING_PARALLELISM,
                0, TimeUnit.SECONDS, new SynchronousQueue<>(),
                Thread.ofPlatform().daemon().name("approok-oauth-sign-", 0).factory()));
    }

    OAuthAuthorizationServerApplication(String name, WiLabsConfig config, ThreadPoolExecutor signingWorkers) {
        super(name, config);
        this.signingWorkers = signingWorkers;
    }

    @Override
    public void stopApplication(Handler<AsyncResult<Void>> handler) {
        signingWorkers.shutdownNow();
        super.stopApplication(handler);
    }

    /**
     * Supplies issuer, registered clients and optional browser login settings before deployment.
     *
     * @param configuration the configuration reported by the node
     */
    public void setOAuthAuthorizationServerConfig(JsonObject configuration) {
        this.configuration = configuration;
    }

    @Override
    public NodeType nodeType() {
        return NodeType.OAuthAuthorizationServerApp;
    }

    @Override
    protected boolean rejectPipelinedRequests() {
        return true;
    }

    @Override
    protected void prepareRoutes(Handler<AsyncResult<RouteConfiguration>> handler) {
        try {
            runOnWorker(ignored -> {
                var prepared = prepareOAuthRoutes();
                try {
                    runOnContext(onContext -> handler.handle(prepared));
                } catch (RejectedExecutionException failure) {
                    handler.handle(Future.failedFuture(failure));
                }
            });
        } catch (RejectedExecutionException failure) {
            handler.handle(Future.failedFuture(failure));
        }
    }

    private AsyncResult<RouteConfiguration> prepareOAuthRoutes() {
        try {
            return Future.succeededFuture(authorizationRoutes());
        } catch (IOException | RuntimeException failure) {
            return Future.failedFuture(failure);
        }
    }

    private RouteConfiguration authorizationRoutes() throws IOException {
        var endpoint = getEndPointConfig();
        if (!endpoint.isSsl() || !"/".equals(endpoint.getRootPath()) || endpoint.isWebSocketEnabled()
                || !endpoint.isUseDefaultBodyHanlder()
                || endpoint.getHttpSecurityConfig().getOauthResourceServer() != null) {
            throw new IllegalArgumentException("OAuth authorization server requires a root HTTPS listener with default body handling");
        }
        if (configuration == null) throw new IllegalArgumentException("oauthAuthorizationServer is required");
        var issuer = OAuthAccessTokens.issuer(required(configuration, "issuer"));
        if (!issuer.getRawPath().isEmpty()) {
            throw new IllegalArgumentException("OAuth authorization server issuer must be an HTTPS origin");
        }
        var audience = required(configuration, "audience");
        var clients = clients(configuration);
        SigningKey key;
        try {
            key = signingKey(configuration);
        } catch (GeneralSecurityException failure) {
            throw new IOException("Cannot initialize the OAuth signing key", failure);
        }
        JsonObject jwks = new JsonObject().put("keys",
                new JsonArray().add(OAuthAccessTokens.publicJwk(key.publicKey(), key.id())));
        boolean clientCredentials = clients.values().stream().anyMatch(c -> c.grants().contains(CLIENT_CREDENTIALS));
        boolean authorizationCode = clients.values().stream().anyMatch(c -> c.grants().contains(OAuthAuthorizationCodeFlow.GRANT));
        JsonArray grants = new JsonArray();
        if (clientCredentials) grants.add(CLIENT_CREDENTIALS);
        JsonArray methods = new JsonArray();
        if (clients.values().stream().anyMatch(c -> c.secret() != null)) methods.add("client_secret_basic");
        if (clients.values().stream().anyMatch(c -> c.secret() == null)) methods.add("none");
        JsonObject metadata = new JsonObject().put("issuer", issuer.toString())
                .put("token_endpoint", issuer.resolve(TOKEN_PATH).toString())
                .put("jwks_uri", issuer.resolve(JWKS_PATH).toString())
                .put("grant_types_supported", grants)
                .put("response_types_supported", new JsonArray())
                .put("token_endpoint_auth_methods_supported", methods)
                .put("scopes_supported", configuration.getJsonArray("scopes"));
        OAuthAuthorizationCodeFlow flow;
        if (authorizationCode) {
            flow = new OAuthAuthorizationCodeFlow(this, issuer, clients, configuration.getJsonObject("userLogin"));
            grants.add(OAuthAuthorizationCodeFlow.GRANT);
            metadata.put("authorization_endpoint", issuer.resolve(OAuthAuthorizationCodeFlow.AUTHORIZE_PATH).toString())
                    .put("response_types_supported", new JsonArray().add("code"))
                    .put("code_challenge_methods_supported", new JsonArray().add("S256"))
                    .put("authorization_response_iss_parameter_supported", true);
        } else {
            flow = null;
        }
        return () -> {
            if (flow != null) flow.register(this);
            getRouter().route(HttpMethod.GET, "/.well-known/oauth-authorization-server")
                    .handler(context -> HttpUtil.endResponse(context.response(), OK, metadata));
            getRouter().route(HttpMethod.GET, JWKS_PATH)
                    .handler(context -> HttpUtil.endResponse(context.response(), OK, jwks));
            getRouter().route(HttpMethod.POST, TOKEN_PATH)
                    .handler(context -> token(context, issuer, audience, clients, key, flow));
        };
    }

    private void token(HttpRoutingContext context, URI issuer, String audience,
            Map<String, Client> clients, SigningKey key, OAuthAuthorizationCodeFlow flow) {
        context.response().headers().set(CACHE_CONTROL, "no-store").set(PRAGMA, "no-cache");
        Map<String, String> parameters;
        try {
            parameters = bodyForm(context);
        } catch (IllegalArgumentException invalid) {
            error(context, BAD_REQUEST, "invalid_request");
            return;
        }
        String grant = parameters.get("grant_type");
        String suppliedClientId = parameters.get("client_id");
        var authorization = context.request().headers().getAll(AUTHORIZATION);
        if (parameters.containsKey("client_secret") || grant == null
                || (suppliedClientId != null && !authorization.isEmpty())
                || (suppliedClientId != null && CLIENT_CREDENTIALS.equals(grant))) {
            error(context, BAD_REQUEST, "invalid_request");
            return;
        }

        String[] credentials = authorization.size() == 1 ? basicCredentials(authorization.getFirst()) : null;
        String clientId = credentials == null ? suppliedClientId : credentials[0];
        Client client = clientId == null ? null : clients.get(clientId);
        if (client == null || (client.secret() == null ? !authorization.isEmpty()
                : credentials == null || !MessageDigest.isEqual(client.secret(), credentials[1].getBytes(StandardCharsets.UTF_8)))) {
            context.response().headers().set(WWW_AUTHENTICATE, "Basic realm=\"OAuth token endpoint\"");
            error(context, UNAUTHORIZED, "invalid_client");
            return;
        }
        if (!CLIENT_CREDENTIALS.equals(grant) && !(flow != null && OAuthAuthorizationCodeFlow.GRANT.equals(grant))) {
            error(context, BAD_REQUEST, "unsupported_grant_type");
            return;
        }
        if (!client.grants().contains(grant)) {
            error(context, BAD_REQUEST, "unauthorized_client");
            return;
        }

        if (CLIENT_CREDENTIALS.equals(grant)) {
            String scope = client.allowedScope(parameters.get("scope"));
            if (scope == null) {
                error(context, BAD_REQUEST, "invalid_scope");
                return;
            }
            issueToken(context, () -> new IssuedToken(OAuthAccessTokens.signClientCredentials(key.publicKey(), key.privateKey(),
                    key.id(), issuer.toString(), audience, clientId, scope, LIFETIME_SECONDS), scope));
            return;
        }

        String code = parameters.get("code");
        String redirectUri = parameters.get("redirect_uri");
        String verifier = parameters.get("code_verifier");
        if (code == null || redirectUri == null || verifier == null) {
            error(context, BAD_REQUEST, "invalid_request");
            return;
        }
        issueToken(context, () -> {
            // Redeem the single-use code only after a worker accepts the signing job.
            var exchange = flow.exchange(clientId, code, redirectUri, verifier);
            return exchange == null ? null : new IssuedToken(OAuthAccessTokens.signUser(key.publicKey(),
                    key.privateKey(), key.id(), issuer.toString(), audience, clientId,
                    exchange.subject(), exchange.scope(), LIFETIME_SECONDS), exchange.scope());
        });
    }

    private void issueToken(HttpRoutingContext context, Supplier<IssuedToken> issue) {
        CompletableFuture<IssuedToken> outcome;
        try {
            outcome = CompletableFuture.supplyAsync(() -> signingWorkers.isShutdown() ? null : issue.get(), signingWorkers);
        } catch (RejectedExecutionException unavailable) {
            error(context, SERVICE_UNAVAILABLE, "temporarily_unavailable");
            return;
        }
        var channel = context.response().getChannelContext().channel();
        outcome.whenCompleteAsync((issued, failure) -> {
            if (!channel.isActive()) return;
            if (signingWorkers.isShutdown()) {
                error(context, SERVICE_UNAVAILABLE, "temporarily_unavailable");
            } else if (failure != null) {
                error(context, INTERNAL_SERVER_ERROR, "server_error");
            } else if (issued == null) {
                error(context, BAD_REQUEST, "invalid_grant");
            } else {
                HttpUtil.endResponse(context.response(), OK, new JsonObject().put("access_token", issued.value())
                        .put("token_type", "Bearer").put("expires_in", LIFETIME_SECONDS).put("scope", issued.scope()));
            }
        }, channel.eventLoop());
    }

    private record IssuedToken(String value, String scope) {}

    static Map<String, String> bodyForm(HttpRoutingContext context) {
        String type = context.request().contentType();
        if (type == null || !"application/x-www-form-urlencoded".equalsIgnoreCase(type.split(";", 2)[0].trim())
                || context.getBody() == null || context.getBody().length() > MAX_TOKEN_REQUEST_LENGTH) {
            throw new IllegalArgumentException("Expected an OAuth form");
        }
        return form(context.getBodyAsString());
    }


    static Map<String, String> form(String body) {
        if (body == null || body.length() > MAX_TOKEN_REQUEST_LENGTH) {
            throw new IllegalArgumentException("Invalid OAuth parameters");
        }
        Map<String, String> parameters = new LinkedHashMap<>();
        for (String field : body.split("&")) {
            if (field.isEmpty()) continue;
            String[] parts = field.split("=", 2);
            String name = URLDecoder.decode(parts[0], StandardCharsets.UTF_8);
            String value = parts.length == 2 ? URLDecoder.decode(parts[1], StandardCharsets.UTF_8) : "";
            if (parameters.putIfAbsent(name, value) != null) {
                throw new IllegalArgumentException("Repeated OAuth parameter");
            }
        }
        return parameters;
    }

    private static String[] basicCredentials(String authorization) {
        if (!authorization.regionMatches(true, 0, "Basic ", 0, 6)) return null;
        try {
            String payload = new String(Base64.getDecoder().decode(authorization.substring(6).strip()),
                    StandardCharsets.UTF_8);
            int colon = payload.indexOf(':');
            if (colon <= 0) return null;
            return new String[] { URLDecoder.decode(payload.substring(0, colon), StandardCharsets.UTF_8),
                    URLDecoder.decode(payload.substring(colon + 1), StandardCharsets.UTF_8) };
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static Map<String, Client> clients(JsonObject config) {
        Set<String> supported = scopes(config.getJsonArray("scopes"));
        JsonObject registrations = config.getJsonObject("clients");
        if (registrations == null || registrations.fieldNames().isEmpty()) {
            throw new IllegalArgumentException("At least one OAuth client is required");
        }
        Map<String, Client> clients = new LinkedHashMap<>();
        for (String id : registrations.fieldNames()) {
            if (id.isBlank()) throw new IllegalArgumentException("Blank OAuth client ID");
            JsonObject registration = registrations.getJsonObject(id);
            if (registration == null) throw new IllegalArgumentException("Invalid OAuth client registration");
            var configuredGrants = registration.getJsonArray("grantTypes");
            Set<String> grants = scopes(configuredGrants);
            if (!Set.of(CLIENT_CREDENTIALS, OAuthAuthorizationCodeFlow.GRANT).containsAll(grants)) {
                throw new IllegalArgumentException("Unsupported OAuth client grant");
            }
            String secret = registration.getString("secret");
            if ((secret == null && (registration.containsKey("secret") || grants.contains(CLIENT_CREDENTIALS)))
                    || (secret != null && secret.isBlank())) {
                throw new IllegalArgumentException("An OAuth confidential client secret is required");
            }
            Set<String> allowed = scopes(registration.getJsonArray("scopes"));
            if (!supported.containsAll(allowed)) {
                throw new IllegalArgumentException("OAuth client has an unregistered scope");
            }
            Set<String> redirectUris = redirectUris(registration.getJsonArray("redirectUris"));
            if (grants.contains(OAuthAuthorizationCodeFlow.GRANT) && redirectUris.isEmpty()) {
                throw new IllegalArgumentException("Authorization Code clients require registered redirect URIs");
            }
            clients.put(id, new Client(secret == null ? null : secret.getBytes(StandardCharsets.UTF_8),
                    allowed, grants, redirectUris));
        }
        return Map.copyOf(clients);
    }

    private static Set<String> redirectUris(JsonArray config) {
        if (config == null) return Set.of();
        Set<String> redirects = new LinkedHashSet<>();
        for (int i = 0; i < config.size(); i++) {
            String value = config.getString(i);
            URI uri = OAuthAccessTokens.httpsUri(value);
            if (uri.getRawQuery() != null && !java.util.Collections.disjoint(form(uri.getRawQuery()).keySet(),
                    Set.of("code", "state", "error", "error_description", "error_uri", "iss"))) {
                throw new IllegalArgumentException("Redirect URI uses reserved authorization response parameters");
            }
            redirects.add(value);
        }
        return Set.copyOf(redirects);
    }


    private static Set<String> scopes(JsonArray config) {
        if (config == null || config.size() == 0) throw new IllegalArgumentException("OAuth scopes are required");
        Set<String> scopes = new LinkedHashSet<>();
        for (int i = 0; i < config.size(); i++) {
            if (!scopes.add(OAuthAccessTokens.scope(config.getString(i)))) {
                throw new IllegalArgumentException("Duplicate OAuth scope");
            }
        }
        return java.util.Collections.unmodifiableSet(scopes);
    }

    private static SigningKey signingKey(JsonObject config) throws GeneralSecurityException, IOException {
        Path file = Path.of(required(config, "signingKeyRef"));
        String alias = required(config, "signingKeyAlias");
        char[] password = required(config, "signingKeyPassword").toCharArray();
        try {
            KeyStore keyStore = KeyStore.getInstance(file.toFile(), password);
            var certificate = keyStore.getCertificate(alias);
            if (certificate == null || !(certificate.getPublicKey() instanceof RSAPublicKey publicKey)
                    || !(keyStore.getKey(alias, password) instanceof RSAPrivateKey privateKey)
                    || publicKey.getModulus().bitLength() < 2048
                    || !publicKey.getModulus().equals(privateKey.getModulus())) {
                throw new GeneralSecurityException("OAuth signing requires an RSA key pair of at least 2048 bits");
            }
            return new SigningKey(publicKey, privateKey, OAuthAccessTokens.keyId(publicKey));
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    static String required(JsonObject config, String name) {
        String value = config.getString(name);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Missing OAuth setting: " + name);
        return value;
    }

    private static void error(HttpRoutingContext context, HttpResponseStatus status, String error) {
        HttpUtil.endResponse(context.response(), status, new JsonObject().put("error", error));
    }

    /**
     * Stores the client settings used to validate OAuth requests.
     */
    record Client(byte[] secret, Set<String> scopes, Set<String> grants, Set<String> redirectUris) {
        String allowedScope(String requested) {
            if (requested == null) return String.join(" ", scopes);
            try {
                return scopes.containsAll(Arrays.stream(requested.split(" ", -1)).map(OAuthAccessTokens::scope).toList())
                        ? requested : null;
            } catch (IllegalArgumentException invalid) {
                return null;
            }
        }
    }

    /**
     * Pairs the access token's key identifier with its signing key material.
     */
    private record SigningKey(RSAPublicKey publicKey, RSAPrivateKey privateKey, String id) {
    }
}
