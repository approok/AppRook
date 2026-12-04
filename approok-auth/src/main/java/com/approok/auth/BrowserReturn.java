package com.approok.auth;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

import com.approok.web.config.HttpServerConfig;
import com.approok.web.http.route.HttpRouteMatcher;

/** Builds a callback return location from a configured path on the CRM origin. */
final class BrowserReturn {
    private static final Pattern PATH = Pattern.compile("(?:/[A-Za-z0-9_-]+)+");

    private BrowserReturn() {}

    static String path(HttpServerConfig endpoint, String configured) {
        if (configured == null) return null;
        String root = HttpRouteMatcher.path(endpoint.getRootPath());
        String full = "/".equals(root) ? configured : root + configured;
        if (!PATH.matcher(configured).matches() || !PATH.matcher(full).matches()) {
            throw new IllegalArgumentException("Browser returnPath must name a local endpoint path");
        }
        return full;
    }

    static String location(String path, String operation, String outcome) {
        return path + "?" + operation + "=" + URLEncoder.encode(outcome, StandardCharsets.UTF_8);
    }
}
