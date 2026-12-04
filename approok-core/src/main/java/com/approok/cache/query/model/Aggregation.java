package com.approok.cache.query.model;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.io.Serializable;

/**
 * Selects how matching entries contribute to a result. Use
 * {@link com.approok.cache.query.expr.CacheQuery#minBy(String)} or its maximum counterpart
 * for a winning row. Use the count builders with the scalar aggregate API for a count.
 */
public final class Aggregation implements Serializable {

    private static final long serialVersionUID = 1L;

    /** Op. */
    @JsonProperty("op")
    private AggregationOp op;

    /** Path. */
    @JsonProperty("path")
    private PathRef path;

    /** Creates an empty descriptor for deserialization. */
    public Aggregation() {
    }

    /**
     * Pairs an operation with its input path. The constructor stores both references.
     * @param op operation to apply after filtering
     * @param path input field, or null for {@link AggregationOp#COUNT}
     */
    public Aggregation(AggregationOp op, PathRef path) {
        this.op = op;
        this.path = path;
    }

    /** {@return the stored operation, or null for an unconfigured descriptor} */
    public AggregationOp getOp() {
        return op;
    }

    /** {@return the input path, or null when counting whole entries} */
    public PathRef getPath() {
        return path;
    }
}
