package com.approok.cache.query.expr;

import com.approok.cache.query.model.PathRef;

/**
 * Compares resolved values with one literal. With {@code []}, one successful comparison
 * is enough, including for inequality. Missing paths have no values to compare.
 * The row evaluator compares two numbers by double value.
 */
public final class CompareExpr implements Expr {

	@com.fasterxml.jackson.annotation.JsonProperty("op")
	private Operator op; // CMP_EQ, CMP_NE, CMP_GT, CMP_GTE, CMP_LT, CMP_LTE

	@com.fasterxml.jackson.annotation.JsonProperty("left")
	private PathRef left;

	@com.fasterxml.jackson.annotation.JsonProperty("right")
	private Literal right;

	/** Creates an unconfigured node for JSON deserialization. */
	public CompareExpr() {
	}

	/**
	 * Creates a comparison without resolving the path.
	 * @param op one of the {@code CMP_} operators
	 * @param left key or value path to resolve
	 * @param right literal to compare against each resolved value
	 */
	public CompareExpr(Operator op, PathRef left, Literal right) {
		this.op = op;
		this.left = left;
		this.right = right;
	}

	/** {@return the comparison operator} */
	public Operator getOp() {
		return op;
	}

	/** {@return the path on the left side} */
	public PathRef getLeft() {
		return left;
	}

	/** {@return the literal on the right side} */
	public Literal getRight() {
		return right;
	}

	@Override
	public String toString() {
		return toSqlishString();
	}

	@Override
	public void Expr() {
		
	}
}