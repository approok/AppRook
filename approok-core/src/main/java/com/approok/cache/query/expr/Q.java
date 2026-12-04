package com.approok.cache.query.expr;

import java.util.Arrays;
import java.util.stream.Stream;

import com.approok.cache.query.model.OrderBy;
import com.approok.cache.query.model.PathRef;
import com.approok.cache.query.model.RootTarget;
import com.approok.cache.query.model.SortDir;

/**
 * Builds predicate trees for cache requests. Start with {@link #val(String)} or {@link #key()},
 * choose a comparison and finish it with {@link Expr#end()}. Separate wildcard comparisons
 * in an AND can match different elements of the same array. See the package example for
 * ordering a page and building a count.
 */
public final class Q {

	private Q() {
	}

	/*
	 * ------------------------------------------------- Root path builders
	 * -------------------------------------------------
	 */

	/** {@return an operand comparing the complete cache key} */
	public static PathOperand key() {
		return new PathOperand(PathRef.key());
	}

	/**
	 * Selects a field of the entry key.
	 * @param dottedPath dotted path, or null or blank for the whole key
	 * @return a key-root operand
	 */
	public static PathOperand key(String dottedPath) {
		return new PathOperand(new PathRef(RootTarget.KEY, PathRef.parseValue(dottedPath).getSegments()));
	}

	/**
	 * Parses field and array steps from one dotted path.
	 * @param dottedPath value path, or null or blank for the whole value
	 * @return an operand for that path
	 */
	public static PathOperand val(String dottedPath) {
		return new PathOperand(PathRef.parseValue(dottedPath));
	}

	/**
	 * Uses pre-split segments as supplied. For a wildcard, pass {@code "items", "[]", "id"}.
	 * @param segments steps from the value root, or an empty array for the whole value
	 * @return an operand backed by the supplied segments
	 */
	public static PathOperand val(String... segments) {
		return new PathOperand(new PathRef(RootTarget.VALUE, segments));
	}

	/*
	 * ------------------------------------------------- Logical composition
	 * -------------------------------------------------
	 */

	/**
	 * Combines child predicates with short-circuit evaluation. With no children the row evaluator matches all entries.
	 * @param exprs child predicates in evaluation order
	 * @return a predicate testing all children
	 */
	public static Expr and(Expr... exprs) {
		return new LogicExpr(Operator.LOGICAL_AND, Arrays.asList(exprs));
	}

	/**
	 * Combines child predicates with short-circuit evaluation. With no children the row evaluator matches all entries.
	 * @param exprs child predicates in evaluation order
	 * @return a predicate testing any children
	 */
	public static Expr or(Expr... exprs) {
		return new LogicExpr(Operator.LOGICAL_OR, Arrays.asList(exprs));
	}

	/**
	 * Negates an entry-level predicate.
	 * @param expr predicate to evaluate
	 * @return the negated predicate
	 */
	public static Expr not(Expr expr) {
		return new NotExpr(expr);
	}

	/*
	 * ------------------------------------------------- Direct (non-fluent) helpers
	 * (optional style) -------------------------------------------------
	 */

	/**
	 * Compares a path with a constant converted by {@link Literal#fromObject(Object)}.
	 * @param path path to resolve
	 * @param value comparison constant
	 * @return an equality predicate
	 */
	public static CompareExpr eq(PathRef path, Object value) {
		return new CompareExpr(Operator.CMP_EQ, path, Literal.fromObject(value));
	}

	/**
	 * Builds a membership predicate over zero or more constants.
	 * @param path path to resolve
	 * @param values candidate constants converted to literals
	 * @return a predicate matching any resolved value equal to a candidate
	 */
	public static InExpr in(PathRef path, Object... values) {
		var lits = Stream.of(values).map(Literal::fromObject).toList();
		return new InExpr(path, lits);
	}

	/**
	 * Tests for a case-insensitive, literal substring. For percent and underscore wildcards,
	 * use {@link PathOperand#like(String)}.
	 * @param path text field to search
	 * @param pattern literal substring
	 * @return a contains predicate
	 */
	public static LikeExpr like(PathRef path, String pattern) {
		return new LikeExpr(Operator.LIKE_CONTAINS, path, pattern, false);
	}

	/**
	 * Tests for at least one non-null result at a path.
	 * @param path key or value path
	 * @return the path predicate
	 */
	public static ExistsExpr exists(PathRef path) {
		return new ExistsExpr(path);
	}

	/**
	 * Tests for no non-null results at a path.
	 * @param path key or value path
	 * @return the path predicate
	 */
	public static IsNullExpr isNull(PathRef path) {
		return new IsNullExpr(path);
	}

	/*
	 * ------------------------------------------------- PathOperand: fluent
	 * operators for a specific path
	 * -------------------------------------------------
	 */

	/**
	 * An intermediate step in the fluent builder. Call a comparison, text or existence method
	 * to produce an evaluable predicate, or use {@link #path()} to obtain the descriptor.
	 */
	public static final class PathOperand implements Expr {
		private final PathRef left;

		/**
		 * Wraps an existing path for fluent comparisons.
		 * @param left key or value path
		 */
		public PathOperand(PathRef left) {
			this.left = left;
		}

		/** {@return a fresh unrestricted row query} */
		public static CacheQuery all() {
			return CacheQuery.all();
		}

		/**
		 * Creates a match-all query with pruning enabled.
		 * @param targets eligible top-level value fields, or null or empty for all
		 * @return a new query
		 */
		public static CacheQuery allPruned(String... targets) {
			return CacheQuery.allPruned(targets);
		}

		/** {@return the underlying path, which can also be passed to the non-fluent helpers} */
		public PathRef path() {
			return left;
		}

		/**
		 * Builds a case-insensitive whole-string pattern. Percent matches any sequence and an
		 * underscore matches one character. For example, {@code Q.val("code").like("T-1%")}.
		 * @param sqlLikePattern wildcard pattern, null or empty for an empty string
		 * @return a regex predicate
		 */
		public LikeExpr like(String sqlLikePattern) {
			return like(sqlLikePattern, false);
		}

		/**
		 * Translates percent into a repeated-character wildcard and underscore into a single-character
		 * wildcard. Other characters are literal. For example, with case sensitivity enabled,
		 * {@code Q.val("code").like("A_", true)} matches {@code "A1"}.
		 * @param sqlLikePattern wildcard expression, or null for the empty pattern
		 * @param caseSensitive true to preserve letter case
		 * @return the compiled pattern descriptor
		 */
		public LikeExpr like(String sqlLikePattern, boolean caseSensitive) {
			String regex = Q.sqlLikeToRegex(sqlLikePattern);
			return new LikeExpr(Operator.LIKE_REGEX, left, regex, caseSensitive);
		}

		/* Comparisons */
		/**
		 * Tests whether any resolved value is equal to the supplied constant.
		 * @param value comparison constant converted by {@link Literal#fromObject(Object)}
		 * @return the comparison predicate
		 */
		public CompareExpr eq(Object value) {
			return new CompareExpr(Operator.CMP_EQ, left, Literal.fromObject(value));
		}

		/**
		 * Tests whether any resolved value is unequal to the supplied constant.
		 * @param value comparison constant converted by {@link Literal#fromObject(Object)}
		 * @return the comparison predicate
		 */
		public CompareExpr ne(Object value) {
			return new CompareExpr(Operator.CMP_NE, left, Literal.fromObject(value));
		}

		/**
		 * Tests whether any resolved value is greater than the supplied constant.
		 * @param value comparison constant converted by {@link Literal#fromObject(Object)}
		 * @return the comparison predicate
		 */
		public CompareExpr gt(Object value) {
			return new CompareExpr(Operator.CMP_GT, left, Literal.fromObject(value));
		}

		/**
		 * Tests whether any resolved value is greater than or equal to the supplied constant.
		 * @param value comparison constant converted by {@link Literal#fromObject(Object)}
		 * @return the comparison predicate
		 */
		public CompareExpr gte(Object value) {
			return new CompareExpr(Operator.CMP_GTE, left, Literal.fromObject(value));
		}

		/**
		 * Tests whether any resolved value is less than the supplied constant.
		 * @param value comparison constant converted by {@link Literal#fromObject(Object)}
		 * @return the comparison predicate
		 */
		public CompareExpr lt(Object value) {
			return new CompareExpr(Operator.CMP_LT, left, Literal.fromObject(value));
		}

		/**
		 * Tests whether any resolved value is less than or equal to the supplied constant.
		 * @param value comparison constant converted by {@link Literal#fromObject(Object)}
		 * @return the comparison predicate
		 */
		public CompareExpr lte(Object value) {
			return new CompareExpr(Operator.CMP_LTE, left, Literal.fromObject(value));
		}

		/* IN */
		/**
		 * Matches a resolved value against the supplied constants.
		 * @param values candidates, with an empty array matching no values
		 * @return the membership predicate
		 */
		public InExpr in(Object... values) {
			var lits = Stream.of(values).map(Literal::fromObject).toList();
			return new InExpr(left, lits);
		}

		/* LIKE family (case-insensitive by default) */
		/**
		 * Tests text values against a literal substring ignoring case.
		 * @param pattern literal substring
		 * @return the text predicate
		 */
		public LikeExpr contains(String pattern) {
			return new LikeExpr(Operator.LIKE_CONTAINS, left, pattern, false);
		}

		/**
		 * Tests text values against a literal substring.
		 * @param pattern literal substring
		 * @param cs true to preserve case during matching
		 * @return the text predicate
		 */
		public LikeExpr contains(String pattern, boolean cs) {
			return new LikeExpr(Operator.LIKE_CONTAINS, left, pattern, cs);
		}

		/**
		 * Tests text values against a literal prefix ignoring case.
		 * @param pattern literal prefix
		 * @return the text predicate
		 */
		public LikeExpr startsWith(String pattern) {
			return new LikeExpr(Operator.LIKE_STARTS_WITH, left, pattern, false);
		}

		/**
		 * Tests text values against a literal prefix.
		 * @param pattern literal prefix
		 * @param cs true to preserve case during matching
		 * @return the text predicate
		 */
		public LikeExpr startsWith(String pattern, boolean cs) {
			return new LikeExpr(Operator.LIKE_STARTS_WITH, left, pattern, cs);
		}

		/**
		 * Tests text values against a literal suffix ignoring case.
		 * @param pattern literal suffix
		 * @return the text predicate
		 */
		public LikeExpr endsWith(String pattern) {
			return new LikeExpr(Operator.LIKE_ENDS_WITH, left, pattern, false);
		}

		/**
		 * Tests text values against a literal suffix.
		 * @param pattern literal suffix
		 * @param cs true to preserve case during matching
		 * @return the text predicate
		 */
		public LikeExpr endsWith(String pattern, boolean cs) {
			return new LikeExpr(Operator.LIKE_ENDS_WITH, left, pattern, cs);
		}

		/**
		 * Tests text values against a whole-string Java regular expression ignoring case.
		 * @param pattern whole-string Java regular expression
		 * @return the text predicate
		 * @see java.util.regex.Pattern
		 */
		public LikeExpr regex(String pattern) {
			return new LikeExpr(Operator.LIKE_REGEX, left, pattern, false);
		}

		/**
		 * Tests text values against a whole-string Java regular expression.
		 * @param pattern whole-string Java regular expression
		 * @param cs true to preserve case during matching
		 * @return the text predicate
		 * @see java.util.regex.Pattern
		 */
		public LikeExpr regex(String pattern, boolean cs) {
			return new LikeExpr(Operator.LIKE_REGEX, left, pattern, cs);
		}

		/* Predicates */
		/** {@return a predicate testing for at least one non-null result at this path} */
		public ExistsExpr exists() {
			return new ExistsExpr(left);
		}

		/** {@return a predicate testing for no non-null results at this path} */
		public IsNullExpr isNull() {
			return new IsNullExpr(left);
		}

		@Override
		public String toString() {
			return left.toString();
		}

		@Override
		public void Expr() {
			// TODO Auto-generated method stub

		}
	}

	static String sqlLikeToRegex(String pattern) {
		if (pattern == null || pattern.isEmpty()) {
			return "^$";
		}
		StringBuilder sb = new StringBuilder();
		sb.append("^");
		for (int i = 0; i < pattern.length(); i++) {
			char c = pattern.charAt(i);
			switch (c) {
			case '%':
				sb.append(".*");
				break;
			case '_':
				sb.append('.');
				break;
			case '\\':
				sb.append("\\\\");
				break;
			case '.':
			case '[':
			case ']':
			case '{':
			case '}':
			case '(':
			case ')':
			case '+':
			case '-':
			case '^':
			case '$':
			case '|':
			case '?':
			case '*':
				sb.append('\\').append(c);
				break;
			default:
				sb.append(c);
			}
		}
		sb.append("$");
		return sb.toString();
	}

	/*
	 * ------------------------------------------------- ORDER BY helpers
	 * -------------------------------------------------
	 */

	/**
	 * Creates an ascending sort clause for the entry value.
	 * @param valuePath dotted field path
	 * @return the clause to pass to {@link CacheQuery#orderBy(OrderBy...)}
	 */
	public static OrderBy orderBy(String valuePath) {
		return new OrderBy(PathRef.parseValue(valuePath), SortDir.ASC);
	}

	/**
	 * Creates a sort clause for the entry value.
	 * @param valuePath dotted field path
	 * @param dir sort direction, or null for ascending
	 * @return the clause to pass to {@link CacheQuery#orderBy(OrderBy...)}
	 */
	public static OrderBy orderBy(String valuePath, SortDir dir) {
		return new OrderBy(PathRef.parseValue(valuePath), dir);
	}

	/**
	 * Creates a sort clause for the entry key.
	 * @param keyPath dotted field path
	 * @param dir sort direction, or null for ascending
	 * @return the clause to pass to {@link CacheQuery#orderBy(OrderBy...)}
	 */
	public static OrderBy orderByKey(String keyPath, SortDir dir) {
		return new OrderBy(new PathRef(RootTarget.KEY, PathRef.parseValue(keyPath).getSegments()), dir);
	}

	/*
	 * ------------------------------------------------- Query helper
	 * -------------------------------------------------
	 */

	/**
	 * Enables pruning on the supplied query.
	 * @param q query to modify
	 * @return the same query
	 */
	public static CacheQuery pruned(CacheQuery q) {
		return q.pruneMatches(true);
	}
}
