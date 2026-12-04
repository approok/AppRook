package com.approok.web.http.route;

import java.util.List;
import java.util.Objects;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.web.http.HttpEndpoint;
import io.netty.handler.codec.http.HttpScheme;

/**
 * Immutable, versioned snapshot of one listening REST node.
 *
 * @param nodeId cluster node identifier
 * @param instance instance for this operation
 * @param revision revision for this operation
 * @param ready whether ready is enabled
 * @param rootPath application route prefix
 * @param endpoint endpoint for this operation
 * @param routes routes for this operation
 */
public record HttpRouteCatalog(String nodeId, String instance, long revision, boolean ready,
        String rootPath, HttpEndpoint endpoint, List<HttpRouteDescriptor> routes) {
    public static final int VERSION = 1;

    /**
     * Creates a HTTP route catalog using the supplied settings.
     *
     * @param nodeId cluster node identifier
     * @param instance instance for this operation
     * @param revision revision for this operation
     * @param ready whether ready is enabled
     * @param rootPath application route prefix
     * @param endpoint endpoint for this operation
     * @param routes routes for this operation
     */
    public HttpRouteCatalog {
        Objects.requireNonNull(nodeId);
        Objects.requireNonNull(instance);
        Objects.requireNonNull(rootPath);
        Objects.requireNonNull(endpoint);
        if (revision < 0) throw new IllegalArgumentException("Invalid revision");
        routes = List.copyOf(routes);
    }

    /**
     * Encodes the fields of this HTTP route catalog as a JSON object.
     *
     * @return JSON object containing the serialized fields
     */
    public JsonObject toJson() {
        JsonArray entries = new JsonArray();
        routes.forEach(route -> entries.add(route.toJson()));
        return new JsonObject().put("version", VERSION).put("nodeId", nodeId).put("instance", instance)
                .put("revision", revision).put("ready", ready).put("rootPath", rootPath)
                .put("host", endpoint.getHost()).put("port", endpoint.getPort())
                .put("ssl", endpoint.getHttpScheme().equals(HttpScheme.HTTPS)).put("routes", entries);
    }

    /**
     * Creates a HTTP route catalog from the supplied JSON.
     *
     * @param json JSON object containing the input fields
     * @return the resulting HTTP route catalog
     */
    public static HttpRouteCatalog fromJson(JsonObject json) {
        if (!Integer.valueOf(VERSION).equals(json.getInteger("version")))
            throw new IllegalArgumentException("Unsupported HTTP route catalog version");
        java.util.ArrayList<HttpRouteDescriptor> routes = new java.util.ArrayList<>();
        JsonArray entries = json.getJsonArray("routes");
        for (int i = 0; i < entries.size(); i++) routes.add(HttpRouteDescriptor.fromJson(entries.getJsonObject(i)));
        return new HttpRouteCatalog(json.getString("nodeId"), json.getString("instance"),
                json.getLong("revision"), Boolean.TRUE.equals(json.getBoolean("ready")), json.getString("rootPath"),
                new HttpEndpoint(Boolean.TRUE.equals(json.getBoolean("ssl")) ? HttpScheme.HTTPS : HttpScheme.HTTP,
                        json.getString("host"), json.getInteger("port")), routes);
    }
}
