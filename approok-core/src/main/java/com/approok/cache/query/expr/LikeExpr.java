package com.approok.cache.query.expr;

import com.approok.cache.query.model.PathRef;

/**
 * Tests each resolved character sequence until one matches. Regex matching covers the
 * whole string. Case-insensitive evaluation lowercases both the input and the pattern.
 */
public final class LikeExpr implements Expr {

    @com.fasterxml.jackson.annotation.JsonProperty("op")
    private Operator op; // LIKE_CONTAINS / LIKE_STARTS_WITH / LIKE_ENDS_WITH / LIKE_REGEX

    @com.fasterxml.jackson.annotation.JsonProperty("left")
    private PathRef left;

    @com.fasterxml.jackson.annotation.JsonProperty("pattern")
    private String pattern;

    @com.fasterxml.jackson.annotation.JsonProperty("caseSensitive")
    private Boolean caseSensitive;

    /** Creates an unconfigured node for JSON deserialization. */
    public LikeExpr() {}

    /**
     * Creates a text predicate.
     * @param op a {@code LIKE_} operator
     * @param left path to the text to match
     * @param pattern search text or Java regular expression according to the operator, null for empty text
     * @param caseSensitive true to preserve case, false or null to fold case
     */
    public LikeExpr(Operator op, PathRef left, String pattern, Boolean caseSensitive) {
        this.op = op;
        this.left = left;
        this.pattern = pattern;
        this.caseSensitive = caseSensitive;
    }

    /** {@return the text operation} */
    public Operator getOp() { return op; }
    /** {@return the path being searched} */
    public PathRef getLeft() { return left; }
    /** {@return the search text or regular expression} */
    public String getPattern() { return pattern; }
    /** {@return the stored case flag, possibly null} */
    public Boolean getCaseSensitive() { return caseSensitive; }

    @Override public String toString() { return toSqlishString(); }

	@Override
	public void Expr() {
		// TODO Auto-generated method stub
		
	}
}