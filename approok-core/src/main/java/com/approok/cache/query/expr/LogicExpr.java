package com.approok.cache.query.expr;

/**
 * Combines predicates in order, short-circuiting AND at the first failure and OR at the
 * first match. The row evaluator treats an empty child list as a match for either operator.
 */
public final class LogicExpr implements Expr {

	@com.fasterxml.jackson.annotation.JsonProperty("op")
	private Operator op; // must be LOGICAL_AND or LOGICAL_OR

	@com.fasterxml.jackson.annotation.JsonProperty("children")
	private java.util.List<Expr> children;

	/** Creates an unconfigured node for JSON deserialization. */
	public LogicExpr() {
	}

	/**
	 * Stores the child list by reference.
	 * @param op {@link Operator#LOGICAL_AND} or {@link Operator#LOGICAL_OR}
	 * @param children ordered predicates
	 */
	public LogicExpr(Operator op, java.util.List<Expr> children) {
		this.op = op;
		this.children = children;
	}

	/** {@return the connective applied to the children} */
	public Operator getOp() {
		return op;
	}

	/** {@return the supplied predicates in evaluation order} */
	public java.util.List<Expr> getChildren() {
		return children;
	}

	@Override
	public String toString() {
		return toSqlishString();
	}

	@Override
	public void Expr() {
	}
}
