package com.approok.cache.query.expr;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.approok.cache.query.model.PathRef;

/**
 * Matches when the path yields no non-null values. This includes a missing field, an
 * explicit null and a wildcard expansion with no non-null results.
 */
public final class IsNullExpr implements Expr {

    @JsonProperty("path")
    private PathRef path; 
    @Override
	public void Expr() {

	}
    /** Creates an unconfigured node for JSON deserialization. */
    public IsNullExpr() {}

    /**
     * Tests the specified path in each entry.
     * @param path key or value path to resolve
     */
    public IsNullExpr(PathRef path) { this.path = path; }

    /** {@return the path to test} */
    public PathRef getPath() { return path; }

    @Override
    public String toString() { return toSqlishString(); }
}
