package com.approok.web.http.route;

import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;

import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;

/**
 * Combines a node's routing catalog with the OpenAPI operations it chose to publish. Use
 * {@link #fromJson(JsonObject)} to read an advertisement from a peer.
 *
 *
 * @param catalog the advertised channels and their documentation
 * @param operations the published API operation definitions
 */
public record HttpRouteAdvertisement(HttpRouteCatalog catalog, Map<HttpRouteDescriptor, String> operations) {
    private static final int DOCUMENT_VERSION = 1;

    /**
     * Stores the routing catalog and makes a copy of the operation map.
     *
     * @param catalog the advertised channels and their documentation
     * @param operations the published API operation definitions
     */
    public HttpRouteAdvertisement {
        operations = Map.copyOf(operations);
    }

    /**
     * Encodes the routing catalog and adds a versioned OpenAPI section when there are published
     * operations.
     *
     * @return the advertisement to send to peers
     */
    public JsonObject toJson() {
        JsonObject json = catalog.toJson();
        if (operations.isEmpty()) return json;
        var entries = new JsonArray();
        operations.entrySet().stream().sorted(Map.Entry.comparingByKey(Comparator
                .comparing(HttpRouteDescriptor::path).thenComparing(HttpRouteDescriptor::method)))
                .forEach(entry -> entries.add(new JsonObject().put("route", entry.getKey().toJson())
                        .put("operation", new JsonObject(entry.getValue()))));
        return json.put("openApi", new JsonObject().put("version", DOCUMENT_VERSION).put("operations", entries));
    }

    /**
     * Reads a peer advertisement. Keeps the routing catalog when optional OpenAPI content is
     * invalid or uses an unsupported version.
     *
     * @param json the JSON object to read
     * @return the parsed routing catalog and accepted operations
     */
    public static HttpRouteAdvertisement fromJson(JsonObject json) {
        HttpRouteCatalog catalog = HttpRouteCatalog.fromJson(json);
        Map<HttpRouteDescriptor, String> operations = new HashMap<>();
        try {
            JsonObject openApi = json.getJsonObject("openApi");
            if (openApi != null && Integer.valueOf(DOCUMENT_VERSION).equals(openApi.getInteger("version"))) {
                var routes = new HashSet<>(catalog.routes());
                JsonArray entries = openApi.getJsonArray("operations");
                for (int i = 0; i < entries.size(); i++) {
                    try {
                        JsonObject entry = entries.getJsonObject(i);
                        var route = HttpRouteDescriptor.fromJson(entry.getJsonObject("route"));
                        JsonObject operation = entry.getJsonObject("operation");
                        if (routes.contains(route) && HttpOpenApi.supports(route) && operation.containsKey("responses")) {
                            operations.putIfAbsent(route, operation.encode());
                        }
                    } catch (RuntimeException badOperation) {
                        // A bad documentation contribution must not invalidate the routing entry.
                    }
                }
            }
        } catch (RuntimeException badSection) {
            operations.clear();
        }
        return new HttpRouteAdvertisement(catalog, operations);
    }
}
