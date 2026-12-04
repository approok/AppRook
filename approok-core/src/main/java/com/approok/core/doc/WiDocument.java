package com.approok.core.doc;

import java.io.Serializable;
import java.util.Set;

import com.approok.core.json.JsonObject;

/**
 * A serializable field-oriented value consumed by cache queries. Implementations supply
 * name-based lookup, enumeration and conversion to AppRook JSON.
 */
public interface WiDocument extends Serializable {

    /**
     * Reads a top-level field by name.
     * @param name field name
     * @return the field value, or null if missing or stored as null
     */
    Object get(String name);

    /**
     * {@return the set of top-level field names, whose order and mutability depend on the implementation}
     */
    Set<String> fieldNames();

    /** {@return the document as an AppRook JSON object} */
    JsonObject toJsonObject();
}
