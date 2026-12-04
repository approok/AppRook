package com.approok.cache.query.eval;


import com.fasterxml.jackson.annotation.JsonProperty;

import java.io.Serializable;

/**
 * Carries one result key and value. The value may be shaped by pruning or converted
 * for transport according to the evaluator.
 * @param <V> result value type
 */
public final class ResultEntry< V> implements Serializable {

    private static final long serialVersionUID = 1L;

    /** Key. */
    @JsonProperty("key")
    private Object key;

    /** Value. */
    @JsonProperty("value")
    private V value;

    // Default constructor for Jackson
    /** Creates an empty row for deserialization. */
    public ResultEntry() {
    }

    /**
     * Stores the key and value references.
     * @param key result key
     * @param value result value
     */
    public ResultEntry(Object key, V value) {
        this.key = key;
        this.value = value;
    }

    /** {@return the entry key} */
    public Object getKey() {
        return key;
    }

    /** {@return the returned value, possibly null} */
    public V getValue() {
        return value;
    }
}
