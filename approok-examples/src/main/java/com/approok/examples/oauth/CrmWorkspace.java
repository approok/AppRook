package com.approok.examples.oauth;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;

import com.approok.web.HttpUtil;
import com.approok.web.http.HttpRoutingContext;
import com.approok.web.http.route.HttpRouteMatcher;
import com.approok.web.http.route.HttpRouter;
import io.netty.handler.codec.http.HttpResponseStatus;

/** Serves the example's same-origin browser workspace without including user data in the assets. */
final class CrmWorkspace {
    private final byte[] page = resource("crm.html");
    private final byte[] css = resource("crm.css");
    private final byte[] script = resource("crm.js");

    void register(HttpRouter router, String rootPath) {
        String root = HttpRouteMatcher.path(rootPath);
        String pagePath = "/".equals(root) ? "/crm" : root + "/crm";
        router.browserAuthenticationGet("/crm", context -> {
            if (!pagePath.equals(URI.create(context.request().uri()).getRawPath())) {
                context.response().headers().set("Location", pagePath).set("Cache-Control", "no-store");
                HttpUtil.endResponse(context.response(), HttpResponseStatus.SEE_OTHER);
                return;
            }
            context.response().headers().set("Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self'; "
                    + "connect-src 'self'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'")
                    .set("Referrer-Policy", "no-referrer");
            send(context, "text/html; charset=utf-8", page);
        });
        router.browserAuthenticationGet("/crm.css", context -> send(context, "text/css; charset=utf-8", css));
        router.browserAuthenticationGet("/crm.js", context -> send(context, "text/javascript; charset=utf-8", script));
    }

    private static void send(HttpRoutingContext context, String type, byte[] data) {
        context.response().headers().set("Cache-Control", "no-store").set("X-Content-Type-Options", "nosniff");
        HttpUtil.endResponse(context.response(), HttpResponseStatus.OK, type, data);
    }

    private static byte[] resource(String name) {
        try (var stream = CrmWorkspace.class.getResourceAsStream("/examples/oauth/crm-workspace/" + name)) {
            if (stream == null) throw new IOException("Missing CRM workspace asset " + name);
            return stream.readAllBytes();
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
