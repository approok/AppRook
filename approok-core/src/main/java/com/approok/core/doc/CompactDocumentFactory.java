package com.approok.core.doc;

import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import java.util.Map;

/**
 * Builds array-backed documents while retaining source field iteration order. Choose
 * {@link #fromJsonObject(JsonObject)} to share the original values, or
 * {@link #fromJsonObjectDeep(JsonObject)} to recursively convert AppRook JSON objects
 * and rebuild AppRook JSON arrays. Other values, including existing documents and plain
 * Java collections encountered as values, are carried by reference. Keep each source
 * stable during conversion. The factory holds no mutable state between calls.
 * @author muharrem_ugurelli
 * @since 9.0.27-RC1
 */
public final class CompactDocumentFactory {

    /** Creates a compact document factory. */
    public CompactDocumentFactory() {
    }

    /**
     * Builds a new {@link CompactDocument} from the provided {@link JsonObject},
     * converting any nested {@code JsonObject} or {@code JsonArray} values recursively.
     *
     * @param jo source JSON object (must not be {@code null})
     * @return a lightweight {@link CompactDocument} containing normalized field values
     * @throws IllegalArgumentException if {@code jo} is {@code null}
     */
    public CompactDocument fromJsonObjectDeep(JsonObject jo) {
        if (jo == null) {
            throw new IllegalArgumentException("JsonObject must not be null");
        }

        int size = jo.size();
        String[] names = new String[size];
        Object[] values = new Object[size];

        int i = 0;
        for (Map.Entry<String, Object> e : jo) {
            names[i] = e.getKey();
            values[i] = normalizeDeep(e.getValue());
            i++;
        }

        return new CompactDocument(names, values, size);
    }

    /**
     * Builds a shallow {@link CompactDocument} from the given {@link JsonObject}.
     * <p>
     * Nested {@code JsonObject} or {@code JsonArray} values are not converted.
     * Use {@link #fromJsonObjectDeep(JsonObject)} if recursive normalization is required.
     *
     * @param jo source JSON object (must not be {@code null})
     * @return a shallow {@link CompactDocument} containing original field values
     * @throws IllegalArgumentException if {@code jo} is {@code null}
     */
    public CompactDocument fromJsonObject(JsonObject jo) {
        if (jo == null) {
            throw new IllegalArgumentException("JsonObject must not be null");
        }

        int size = jo.size();
        String[] names = new String[size];
        Object[] values = new Object[size];

        int i = 0;
        for (Map.Entry<String, Object> e : jo) {
            names[i] = e.getKey();
            values[i] = e.getValue();
            i++;
        }

        return new CompactDocument(names, values, size);
    }

    /**
     * Builds a new {@link CompactDocument} from a {@link Map} of String keys and arbitrary values.
     * <p>
     * Nested {@link JsonObject} and {@link JsonArray} values are recursively normalized.
     *
     * @param map source map (must not be {@code null})
     * @return a normalized {@link CompactDocument}
     * @throws IllegalArgumentException if {@code map} is {@code null}
     */
    public CompactDocument fromMapDeep(Map<String, ?> map) {
        if (map == null) {
            throw new IllegalArgumentException("map must not be null");
        }

        int size = map.size();
        String[] names = new String[size];
        Object[] values = new Object[size];

        int i = 0;
        for (Map.Entry<String, ?> e : map.entrySet()) {
            names[i] = e.getKey();
            values[i] = normalizeDeep(e.getValue());
            i++;
        }

        return new CompactDocument(names, values, size);
    }

    /**
     * Recursively normalizes an object value for storage inside a {@link CompactDocument}.
     * <ul>
     *   <li>{@link WiDocument} instances are returned as-is.</li>
     *   <li>{@link JsonObject} instances are recursively converted into
     *       {@link CompactDocument} via {@link #fromJsonObjectDeep(JsonObject)}.</li>
     *   <li>{@link JsonArray} instances are deep-copied, with each element normalized.</li>
     *   <li>Primitive, POJO, and other types are preserved as-is.</li>
     * </ul>
     *
     * @param v the value to normalize (may be {@code null})
     * @return normalized value suitable for use inside a {@link CompactDocument}
     */
    private Object normalizeDeep(Object v) {
        if (v == null) {
            return null;
        }

        // Already normalized or custom WiDocument
        if (v instanceof WiDocument) {
            return v;
        }

        // Nested JsonObject -> CompactDocument (recursive)
        if (v instanceof JsonObject childJo) {
            return fromJsonObjectDeep(childJo);
        }

        // JsonArray -> recursively normalize elements
        if (v instanceof JsonArray ja) {
            JsonArray normalized = new JsonArray();
            for (int i = 0; i < ja.size(); i++) {
                Object elem = ja.getValue(i);
                normalized.add(normalizeDeep(elem));
            }
            return normalized;
        }

        // Primitive or POJO -> unchanged
        return v;
    }
}
