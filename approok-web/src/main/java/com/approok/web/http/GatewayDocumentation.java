package com.approok.web.http;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import com.approok.web.app.GatewayApplication;
import com.approok.web.config.GatewayConfig;
import com.approok.web.http.route.HttpRouteMatcher;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpUtil;

/** Serves the Gateway's own documentation endpoints before forwarding requests. */
final class GatewayDocumentation {
    private static final String SPEC = "/openapi.json";
    private static final String UI = "/swagger-ui";
    private static final String UI_DIRECTORY = UI + "/";

    private GatewayDocumentation() {}

    static FullHttpResponse response(HttpRequest request, GatewayApplication gateway, GatewayConfig config,
                                     String rootPath) {
        if (!config.isOpenApiEnabled() || !HttpMethod.GET.equals(request.method())) return null;
        String uri = request.uri();
        int query = uri.indexOf('?');
        String path = query < 0 ? uri : uri.substring(0, query);
        if (!path.equals(SPEC) && !(config.isSwaggerUiEnabled() && isUiPath(path))) return null;
        if (upstreamOwns(request, gateway, rootPath)) return null;

        if (path.equals(SPEC)) {
            return ok(request, "application/json", utf8(gateway.getRouteTable().openApiDocument(rootPath).encode()));
        }
        if (path.equals(UI)) {
            var redirect = response(request, HttpResponseStatus.TEMPORARY_REDIRECT, new byte[0]);
            redirect.headers().set(HttpHeaderNames.LOCATION, "swagger-ui/");
            return redirect;
        }
        if (path.equals(UI_DIRECTORY)) return ok(request, "text/html; charset=utf-8", SwaggerAssets.INDEX);
        if (path.equals(UI_DIRECTORY + "swagger-ui.css")) return ok(request, "text/css", SwaggerAssets.CSS);
        if (path.equals(UI_DIRECTORY + "swagger-ui-bundle.js")) {
            return ok(request, "text/javascript", SwaggerAssets.SCRIPT);
        }
        return ok(request, "text/javascript", SwaggerAssets.INITIALIZER);
    }

    private static boolean isUiPath(String path) {
        return path.equals(UI) || path.equals(UI_DIRECTORY) || path.equals(UI_DIRECTORY + "swagger-ui.css")
                || path.equals(UI_DIRECTORY + "swagger-ui-bundle.js") || path.equals(UI_DIRECTORY + "initialize.js");
    }

    private static boolean upstreamOwns(HttpRequest request, GatewayApplication gateway, String rootPath) {
        try {
            String upstreamPath = HttpRouteMatcher.stripGatewayPrefix(request.uri(), rootPath);
            return gateway.getRouteTable().hasRoute(request.method().name(), upstreamPath);
        } catch (IllegalArgumentException outsideGatewayRoot) {
            return false;
        }
    }

    private static FullHttpResponse ok(HttpRequest request, String type, byte[] content) {
        var response = response(request, HttpResponseStatus.OK, content);
        response.headers().set(HttpHeaderNames.CONTENT_TYPE, type);
        return response;
    }

    private static FullHttpResponse response(HttpRequest request, HttpResponseStatus status, byte[] content) {
        var response = new DefaultFullHttpResponse(request.protocolVersion(), status, Unpooled.wrappedBuffer(content));
        HttpUtil.setContentLength(response, content.length);
        HttpUtil.setKeepAlive(response, false);
        response.headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store");
        return response;
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Serves the bundled assets used to browse the gateway document.
     */
    private static final class SwaggerAssets {
        private static final byte[] INDEX = utf8("""
                <!doctype html>
                <html lang="en">
                <head>
                  <meta charset="utf-8">
                  <meta name="viewport" content="width=device-width, initial-scale=1">
                  <title>AppRook Gateway API</title>
                  <link rel="stylesheet" href="swagger-ui.css">
                </head>
                <body>
                  <div id="swagger-ui"></div>
                  <script src="swagger-ui-bundle.js"></script>
                  <script src="initialize.js"></script>
                </body>
                </html>
                """);
        private static final byte[] INITIALIZER = utf8("""
                SwaggerUIBundle({
                  dom_id: '#swagger-ui',
                  url: '../openapi.json',
                  deepLinking: true,
                  supportedSubmitMethods: [],
                  validatorUrl: 'none'
                });
                """);
        private static final byte[] CSS = read("swagger-ui.css");
        private static final byte[] SCRIPT = read("swagger-ui-bundle.js");

        private static byte[] read(String resource) {
            String path = "/META-INF/resources/webjars/swagger-ui/5.36.0/" + resource;
            try (var stream = GatewayDocumentation.class.getResourceAsStream(path)) {
                if (stream == null) throw new IOException("Missing bundled resource " + path);
                return stream.readAllBytes();
            } catch (IOException failure) {
                throw new IllegalStateException("Cannot load Swagger UI resource " + resource, failure);
            }
        }
    }
}
