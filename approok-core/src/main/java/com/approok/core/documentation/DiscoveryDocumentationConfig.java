package com.approok.core.documentation;

import java.io.Serializable;

/**
 * Optional read-only documentation served by the active HTTP Discovery listener.
 *
 * @param enabled whether this feature is enabled
 * @param listener the listener to inspect
 * @param path the route path
 * @param access the access policy applied to the operation
 * @param gatewaySwaggerUrl the URL of the gateway's documentation interface
 * @param gatewayOpenApiUrl the URL of the gateway's OpenAPI document
 */
public record DiscoveryDocumentationConfig(boolean enabled, String listener, String path, Access access,
        String gatewaySwaggerUrl, String gatewayOpenApiUrl) implements Serializable {
    /**
     * With no authority configured, access defaults to the loopback interface.
     *
     * @param mode the placement mode of the cache or queue
     * @param requiredAuthority the authority a caller needs to use the route
     */
    public record Access(String mode, String requiredAuthority) implements Serializable {}
}
