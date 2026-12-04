package com.approok.cache.query.expr;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Inverts the result of evaluating its child against the current entry. For example,
 * {@code Q.not(Q.val("items[].id").eq("A"))} excludes an entry containing any matching ID.
 */
public final class NotExpr implements Expr {

	@JsonProperty("child")
	private Expr child;

	@Override
	public void Expr() {

	}

	/** Creates an unconfigured node for JSON deserialization. */
	public NotExpr() {
	}

	/**
	 * Wraps a child predicate.
	 * @param child expression whose result to invert
	 */
	public NotExpr(Expr child) {
		this.child = child;
	}

	/** {@return the predicate to negate} */
	public Expr getChild() {
		return child;
	}

	@Override
	public String toString() {
		return toSqlishString();
	}
}
