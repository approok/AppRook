package com.approok.web.http.route;

import com.approok.core.json.JsonObject;

/**
 * Terminal route metadata advertised to a gateway.
 * @param method HTTP method to match, or null for any method
 * @param path absolute route path starting with a slash
 * @param prefix whether to also match paths within the registered path
 */
public record HttpRouteDescriptor(String method, String path, boolean prefix) {
    /**
     * Creates a HTTP route descriptor with the supplied method, path and prefix.
     *
     * @param method method for this operation
     * @param path filesystem or resource path to use
     * @param prefix whether prefix is enabled
     */
    public HttpRouteDescriptor {
        if (path == null || !path.startsWith("/")) throw new IllegalArgumentException("Invalid route path");
        if (method != null) io.netty.handler.codec.http.HttpMethod.valueOf(method);
    }

    /**
     * Scores an absolute request path by match specificity.
     * @param requestPath path component of the incoming request
     * @return maximum integer for an exact match, prefix length for a prefix match, or minus one
     */
    public int specificity(String requestPath) {
        if (path.equals(requestPath)) return Integer.MAX_VALUE;
        return prefix && HttpRouteMatcher.within(requestPath, path) ? path.length() : -1;
    }

    /**
     * Tests the method restriction.
     * @param requestMethod incoming HTTP method
     * @return whether this descriptor accepts the method
     */
    public boolean accepts(String requestMethod) { return method == null || method.equals(requestMethod); }

    /** {@return the descriptor's JSON representation} */
    public JsonObject toJson() {
        return new JsonObject().put("method", method).put("path", path).put("prefix", prefix);
    }

    /**
     * Parses a descriptor from its JSON form.
     * @param json encoded descriptor fields
     * @return descriptor with the parsed path and method
     */
    public static HttpRouteDescriptor fromJson(JsonObject json) {
        return new HttpRouteDescriptor(json.getString("method"), json.getString("path"),
                Boolean.TRUE.equals(json.getBoolean("prefix")));
    }
}
