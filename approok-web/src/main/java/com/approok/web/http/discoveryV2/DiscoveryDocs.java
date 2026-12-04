package com.approok.web.http.discoveryV2;

import static io.netty.handler.codec.http.HttpResponseStatus.*;

import com.approok.core.app.WiApplication;
import com.approok.core.documentation.DiscoveryDocumentationConfig;
import com.approok.core.type.AuthType;
import com.approok.web.WebSecurity;
import com.approok.web.config.HttpServerConfig;
import com.approok.web.http.HttpRequest;
import com.approok.web.http.HttpServer;
import com.approok.web.http.HttpServerHandlerAdapter;
import com.approok.web.http.HttpServerResponse;
import com.approok.web.http.route.HttpPath;
import com.approok.web.http.route.HttpRouteImpl;
import com.approok.web.http.route.HttpRouteMatcher;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.handler.codec.http.*;
import io.netty.util.ReferenceCountUtil;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import org.apache.commons.net.util.SubnetUtils;

/** Read-only routes on the Discovery listener, after its TLS, CORS and HTTP security handlers. */
final class DiscoveryDocs {
    private static final String DOCS_ROOT = "/com/approok/web/discovery-docs/";
    private static final String THEME_ROOT = "/com/approok/web/ui-theme/";
    /**
     * Pairs bundled discovery documentation with its media type.
     */
    private record Asset(String type, byte[] bytes) {}
    private final Map<String, Asset> assets = new HashMap<>();
    private final HttpServerConfig listener;
    private final WiApplication app;
    private final DiscoveryChannelCatalog catalog;
    private final DiscoveryDocumentationConfig config;
    private final String base;
    private final HttpRouteImpl authority;
    private final boolean loopback;

    DiscoveryDocs(WiApplication app, HttpServerConfig listener, DiscoveryChannelCatalog catalog,
                  DiscoveryDocumentationConfig config) throws IOException {
        this.listener = listener;
        this.catalog = catalog;
        this.config = config;
        this.app = app;
        String path = config.path() == null ? "/docs" : config.path();
        if (config.listener() != null && !"discovery".equals(config.listener())
                || !path.matches("(/[A-Za-z0-9_-]+)+")
                || List.of("discoveryRequest", "joinRequest", "joinStatus").contains(path.substring(1).split("/")[0]))
            throw new IllegalArgumentException("Invalid documentation listener or path");
        String root = HttpRouteMatcher.path(listener.getRootPath());
        base = (root.equals("/") ? "" : root) + path;
        var access = config.access();
        String role = access == null ? null : access.requiredAuthority();
        String mode = access == null ? null : access.mode();
        loopback = "loopback".equals(mode) || mode == null && role == null;
        if (mode != null && !mode.equals("loopback") && !mode.equals("authority")
                || !loopback && role == null || role != null && !role.matches("(?i)(role|specific):[A-Za-z0-9_.-]+"))
            throw new IllegalArgumentException("Invalid documentation access policy");
        if (listener.getHttpSecurityConfig().getOauthResourceServer() != null)
            throw new IllegalArgumentException("Discovery documentation requires a supported listener authentication policy");
        if (!loopback && !listener.isSsl())
            throw new IllegalArgumentException("Remote documentation access requires HTTPS on the Discovery listener");
        if (role != null && listener.getHttpSecurityConfig().getAuthType() == AuthType.BASIC
                && !(app instanceof com.approok.web.app.AbstractWebApplication))
            throw new IllegalArgumentException("Basic authentication requires an application authentication provider");
        authority = role == null ? null : new HttpRouteImpl(new HttpPath(base,"documentation",HttpMethod.GET,0,true));
        if (authority != null) authority.setAuthorities(role);
        for (String url : new String[]{config.gatewaySwaggerUrl(), config.gatewayOpenApiUrl()}) {
            if (url == null) continue;
            URI uri = URI.create(url);
            if (!List.of("http","https").contains(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null)
                throw new IllegalArgumentException("Invalid Gateway documentation URL");
        }
        load(DOCS_ROOT, "index.html", "text/html; charset=utf-8");
        load(DOCS_ROOT, "styles.css", "text/css; charset=utf-8");
        load(DOCS_ROOT, "catalog.js", "text/javascript; charset=utf-8");
        load(DOCS_ROOT, "examples.json", "application/json");
        load(THEME_ROOT, "theme.css", "text/css; charset=utf-8");
        load(THEME_ROOT, "inter-variable.woff2", "font/woff2");
    }

    private void load(String root, String name, String type) throws IOException {
        try (var input = DiscoveryDocs.class.getResourceAsStream(root + name)) {
            if (input == null) throw new IOException("Missing documentation asset " + name);
            assets.put(name, new Asset(type, input.readAllBytes()));
        }
    }

    void install(HttpServer server) {
        var previous = server.getClientConnected();
        server.onClientConnected(socket -> {
            var pipeline = socket.pipeline();
            if (pipeline.get("discoveryDocs") == null)
                pipeline.addBefore(pipeline.context(HttpServerHandlerAdapter.class).name(), "discoveryDocs",
                    new ChannelInboundHandlerAdapter() {
                private boolean closing;
                @Override public void channelRead(ChannelHandlerContext ctx, Object msg) {
                    if (closing) { ReferenceCountUtil.release(msg); return; }
                    if (msg instanceof HttpRequest request) {
                        String target = request.uri().split("[?]", 2)[0];
                        if (target.equals(base) || target.startsWith(base + "/")) {
                            closing = true;
                            try {
                                request.setChannelContext(ctx);
                                request.initConnection();
                                dispatch(ctx, request, target);
                            } finally { ReferenceCountUtil.release(msg); }
                            return;
                        }
                    }
                    ctx.fireChannelRead(msg);
                }
            });
            if (previous != null) previous.handle(socket);
        });
    }

    private boolean permitted(InetSocketAddress remote) {
        if (remote.getAddress() == null || loopback && !remote.getAddress().isLoopbackAddress()) return false;
        String ip = remote.getAddress().getHostAddress();
        return listener.getAccessEntry().stream().anyMatch(entry -> switch (entry.getAccessEntryType()) {
            case ANY -> true;
            case HOST -> ip.equalsIgnoreCase(entry.getHost()) ||
                    "localhost".equalsIgnoreCase(entry.getHost()) && remote.getAddress().isLoopbackAddress();
            case SUBNET -> new SubnetUtils(entry.getSubNet()).getInfo().isInRange(ip);
            case NODE_NAME -> app.cluster().getAllNodes().stream().anyMatch(node -> node.name().equals(entry.getNodeName())
                    && node.addresses() != null && node.addresses().contains(ip));
            default -> false;
        });
    }

    private void dispatch(ChannelHandlerContext ctx, HttpRequest request, String target) {
        var response = new HttpServerResponse(ctx, request.protocolVersion(), OK, false);
        response.headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store");
        response.headers().set("X-Content-Type-Options", "nosniff");
        response.headers().set("Referrer-Policy", "no-referrer");
        response.headers().set("Content-Security-Policy",
                "default-src 'none'; script-src 'self'; style-src 'self'; font-src 'self'; connect-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'");
        try {
            if (!(ctx.channel().remoteAddress() instanceof InetSocketAddress remote) || !permitted(remote)
                    || loopback && !loopbackHost(request.headers().get(HttpHeaderNames.HOST))) {
                finish(response, FORBIDDEN); return;
            }
            if (!request.method().equals(HttpMethod.GET)) {
                response.headers().set(HttpHeaderNames.ALLOW, "GET");
                finish(response, METHOD_NOT_ALLOWED); return;
            }
            String uri = request.uri();
            if (authority == null) serve(ctx, response, target, uri);
            else WebSecurity.create(app).checkListenerAuthority(listener.getHttpSecurityConfig(), authority, request,
                    auth -> ctx.executor().execute(() -> {
                if (auth.succeeded() && auth.result() != null && "succeeded".equals(auth.result().getString("status"))) {
                    serve(ctx, response, target, uri);
                } else {
                    String scheme = listener.getHttpSecurityConfig().getAuthType() == AuthType.BASIC ? "Basic" : "Bearer";
                    response.headers().set(HttpHeaderNames.WWW_AUTHENTICATE, scheme + " realm=\"Discovery\"");
                    finish(response, UNAUTHORIZED);
                }
            }));
        } catch (RuntimeException failure) { finish(response, FORBIDDEN); }
    }

    private static boolean loopbackHost(String authority) {
        if (authority == null) return false;
        var host = URI.create("http://" + authority);
        if (host.getHost() == null || host.getUserInfo() != null || !host.getRawPath().isEmpty()
                || host.getRawQuery() != null || host.getRawFragment() != null) return false;
        if (host.getHost().equalsIgnoreCase("localhost")) return true;
        var ip = io.netty.util.NetUtil.createInetAddressFromIpAddressString(host.getHost());
        return ip != null && ip.isLoopbackAddress();
    }

    private void serve(ChannelHandlerContext ctx, HttpServerResponse response, String target, String uri) {
        try {
            if (base.equals(target)) {
                response.headers().set(HttpHeaderNames.LOCATION, base.substring(base.lastIndexOf('/') + 1) + "/");
                finish(response, TEMPORARY_REDIRECT); return;
            }
            String path = target.substring(base.length() + 1);
            Asset asset = assets.get(path.isEmpty() ? "index.html" : path);
            if (asset != null) {
                response.headers().set(HttpHeaderNames.CONTENT_TYPE, asset.type());
                response.content().writeBytes(asset.bytes());
                finish(response, OK); return;
            }
            boolean detail = path.equals("api/v1/channel");
            if (!detail && !path.equals("api/v1/channels")) { finish(response, NOT_FOUND); return; }
            var query = new QueryStringDecoder(uri).parameters();
            String scope = param(query,"scope","cluster");
            if (!scope.equals("local") && !scope.equals("cluster")) throw new IllegalArgumentException();
            String id = detail ? param(query,"id","") : null;
            if (detail && id.isEmpty()) throw new IllegalArgumentException();
            int offset = Integer.parseInt(param(query,"offset","0"));
            int limit = Integer.parseInt(param(query,"limit","100"));
            if (offset < 0 || limit < 1 || limit > 250) throw new IllegalArgumentException();
            String protocol = param(query,"protocol",""), text = param(query,"q",""), variant = param(query,"variant",null);
            catalog.submit(() -> {
                var json = catalog.read(scope.equals("cluster"), protocol, text, id, variant, offset, limit);
                if (json == null) return null;
                if (!detail) {
                    var gateway = json.putObject("gateway");
                    if (config.gatewaySwaggerUrl() != null) gateway.put("swaggerUi", config.gatewaySwaggerUrl());
                    if (config.gatewayOpenApiUrl() != null) gateway.put("openApi", config.gatewayOpenApiUrl());
                }
                return json.toString().getBytes(StandardCharsets.UTF_8);
            }).whenCompleteAsync((body, failure) -> {
                if (failure instanceof RejectedExecutionException) {
                    response.headers().set(HttpHeaderNames.RETRY_AFTER, "1");
                    finish(response, SERVICE_UNAVAILABLE);
                } else if (failure != null) {
                    app.logger().error(failure);
                    finish(response, INTERNAL_SERVER_ERROR);
                } else if (body == null) finish(response, NOT_FOUND);
                else {
                    response.headers().set(HttpHeaderNames.CONTENT_TYPE, "application/json; charset=utf-8");
                    response.content().writeBytes(body);
                    finish(response, OK);
                }
            }, ctx.executor());
        } catch (IllegalArgumentException invalid) { finish(response, BAD_REQUEST); }
        catch (RuntimeException failure) { app.logger().error(failure); finish(response, INTERNAL_SERVER_ERROR); }
    }

    private static String param(Map<String,List<String>> values, String key, String fallback) {
        var supplied = values.get(key);
        if (supplied == null) return fallback;
        if (supplied.size() != 1) throw new IllegalArgumentException();
        return supplied.getFirst();
    }

    private static void finish(HttpServerResponse response, HttpResponseStatus status) {
        response.setStatus(status).endAndClose();
    }
}
