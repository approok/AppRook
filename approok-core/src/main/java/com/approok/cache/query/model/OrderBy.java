package com.approok.cache.query.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * One comparison key in the query's ordered list of sort clauses. Earlier clauses take
 * precedence. Use {@link com.approok.cache.query.expr.Q#orderBy(String)} for a single
 * ascending value field.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public final class OrderBy {

    @JsonProperty("path")
    private PathRef path;

    @JsonProperty("dir")
    private SortDir dir = SortDir.ASC;

    /** Creates a descriptor with ascending order and no path for deserialization. */
    public OrderBy() {}

    /**
     * Creates one comparison clause.
     * @param path key or value path to compare
     * @param dir sort direction, or null for the evaluator's ascending order
     */
    public OrderBy(PathRef path, SortDir dir) {
        this.path = path;
        this.dir = dir;
    }

    /** {@return the configured comparison path, or null if unset} */
    public PathRef getPath() { return path; }
    /** {@return the stored direction, possibly null} */
    public SortDir getDir() { return dir; }
}
