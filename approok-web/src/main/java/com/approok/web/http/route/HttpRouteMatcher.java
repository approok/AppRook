package com.approok.web.http.route;

import java.net.URI;

/** Shared gateway/backend path rules. Query strings never participate in routing. */
public final class HttpRouteMatcher {
    private HttpRouteMatcher() {}

    /**
     * Extracts and normalizes the path used for an HTTP route lookup.
     *
     * @param target HTTP request target or route path
     * @return normalized path
     * @throws IllegalArgumentException if the target cannot be interpreted as a route path
     */
    public static String path(String target) {
        try {
            URI uri = new URI(target == null || target.isEmpty() ? "/" : target);
            if (uri.isAbsolute() || uri.getRawAuthority() != null || uri.getRawFragment() != null
                    || uri.getPath() == null || !uri.getPath().startsWith("/")) {
                throw new IllegalArgumentException("Expected an origin-form HTTP request target");
            }
            // Decode exactly once, then normalize dot segments identically at both ends.
            String path = new URI(null, null, uri.getPath(), null).normalize().getPath();
            if (path.equals("/..") || path.startsWith("/../") || path.indexOf('\\') >= 0
                    || path.chars().anyMatch(c -> c < 32 || c == 127)) {
                throw new IllegalArgumentException("Invalid HTTP path");
            }
            while (path.length() > 1 && path.endsWith("/")) path = path.substring(0, path.length() - 1);
            return path;
        } catch (java.net.URISyntaxException e) {
            throw new IllegalArgumentException("Invalid HTTP request target", e);
        }
    }

    /**
     * Returns whether the operation succeeded.
     *
     * @param path filesystem or resource path to use
     * @param prefix prefix for this operation
     * @return whether the operation succeeded
     */
    public static boolean within(String path, String prefix) {
        return path.equals(prefix) || prefix.equals("/") || path.startsWith(prefix + "/");
    }

    /**
     * Strip only a complete, literal gateway prefix; preserve the raw query and escaping.
     *
     * @param target target for this operation
     * @param root root for this operation
     * @return the strip gateway prefix result
     */
    public static String stripGatewayPrefix(String target, String root) {
        path(target); // Validate before forwarding anything.
        String prefix = path(root == null || root.isBlank() ? "/" : root);
        if (prefix.equals("/")) return target;
        int query = target.indexOf('?');
        String rawPath = query < 0 ? target : target.substring(0, query);
        if (!within(rawPath, prefix)) throw new IllegalArgumentException("Request outside gateway rootPath");
        String suffix = rawPath.substring(prefix.length());
        return (suffix.isEmpty() ? "/" : suffix) + (query < 0 ? "" : target.substring(query));
    }
}
