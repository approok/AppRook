package com.approok.cache.query.expr;

import java.util.Arrays;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.approok.cache.query.expr.Q.PathOperand;
import com.approok.cache.util.SqlishPrinter;

/**
 * A cache predicate that can be combined with {@link Q#and(Expr...)} and completed with
 * {@link #end()}. Transport identifies concrete predicates using the JSON property
 * {@code exprType}. Finish a path operand with a comparison or test before using it as a filter.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "exprType")
@JsonSubTypes({
		@JsonSubTypes.Type(value = LogicExpr.class, name = "LOGIC"),
		@JsonSubTypes.Type(value = CompareExpr.class, name = "COMPARE"),
		@JsonSubTypes.Type(value = NotExpr.class, name = "NOT"),
		@JsonSubTypes.Type(value = InExpr.class, name = "IN"),
		@JsonSubTypes.Type(value = LikeExpr.class, name = "LIKE"),
		@JsonSubTypes.Type(value = ExistsExpr.class, name = "EXISTS"),
		@JsonSubTypes.Type(value = IsNullExpr.class, name = "IS_NULL")
})
public sealed interface Expr permits LogicExpr, CompareExpr, NotExpr, InExpr, LikeExpr, ExistsExpr, IsNullExpr, PathOperand {

	/** Compatibility method with no effect in the supplied implementations. */
	void Expr();
	
	/** {@return a new row query using this predicate as its filter} */
	default CacheQuery end() {
		return new CacheQuery().where(this);
	}

	/**
	 * Builds a row query that also filters supported wildcard arrays in returned values.
	 * @param targets top-level value fields eligible for pruning, or null or empty for all
	 * @return a new query using this predicate with pruning enabled
	 */
	default CacheQuery endPruned(String... targets) {
		CacheQuery q = new CacheQuery().where(this).pruneMatches(true);
		if (targets != null && targets.length > 0) {
			q.pruneTargets(Arrays.asList(targets));
		}
		return q;
	}

	/** {@return this predicate rendered for logs, including its literal values} */
	default String toSqlishString() {
		return SqlishPrinter.formatExpr(this);
	}

	/** {@return the same diagnostic text as {@link #toSqlishString()}} */
	default String asString() {
		return toSqlishString();
	}
}
