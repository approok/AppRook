package com.approok.web.config;

import java.io.Serializable;
import java.util.List;

/**
 * Opt-in JWT and route policy for a REST endpoint. Configured endpoints deny unmatched routes.
 *
 * @param issuer the issuer identifier expected in the access token
 * @param audience the intended audience for the access token
 * @param jwksUri the URI of the issuer's public key set
 * @param defaultPolicy the access policy for routes without their own scope rules
 * @param routes the routes included in the configuration or advertisement
 */
public record OAuthResourceServerConfig(String issuer, String audience, String jwksUri,
        String defaultPolicy, List<Route> routes) implements Serializable {

    /**
     * Applies a required scope list to an HTTP method and path.
     *
     * @param method the HTTP request method
     * @param path the route path
     * @param scopes the permissions represented by the OAuth scopes
     */
    public record Route(String method, String path, List<String> scopes) implements Serializable {
    }
}
