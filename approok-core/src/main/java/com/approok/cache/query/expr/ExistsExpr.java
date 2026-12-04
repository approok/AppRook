package com.approok.cache.query.expr;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.approok.cache.query.model.PathRef;

/**
 * Matches when the path resolves to at least one non-null value. A missing field, an
 * explicit null and an empty wildcard expansion all fail this test.
 */
public final class ExistsExpr implements Expr {

	
	
    @JsonProperty("path")
    private PathRef path;
    @Override
	public void Expr() {

	}
    /** Creates an unconfigured node for JSON deserialization. */
    public ExistsExpr() {}

    /**
     * Tests the specified path in each entry.
     * @param path key or value path to resolve
     */
    public ExistsExpr(PathRef path) { this.path = path; }

    /** {@return the path to test} */
    public PathRef getPath() { return path; }

    @Override
    public String toString() { return toSqlishString(); }
}
