package com.approok.cache.util;

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.approok.cache.query.expr.CompareExpr;
import com.approok.cache.query.expr.ExistsExpr;
import com.approok.cache.query.expr.Expr;
import com.approok.cache.query.expr.InExpr;
import com.approok.cache.query.expr.IsNullExpr;
import com.approok.cache.query.expr.LikeExpr;
import com.approok.cache.query.expr.Literal;
import com.approok.cache.query.expr.LogicExpr;
import com.approok.cache.query.expr.NotExpr;
import com.approok.cache.query.expr.Operator;
import com.approok.cache.query.model.OrderBy;
import com.approok.cache.query.model.PathRef;
import com.approok.cache.query.model.RootTarget;
import com.approok.cache.query.model.SortDir;

/**
 * Renders diagnostic text from cache query descriptors. Strings appear in single quotes
 * with embedded quotes doubled. Use the expression tree itself when transmitting a query.
 * {@snippet :
 * import com.approok.cache.query.expr.Q;
 * import com.approok.cache.util.SqlishPrinter;
 *
 * String text = SqlishPrinter.formatExpr(Q.val("customer.name").eq("O'Brien"));
 * // value().customer.name = 'O''Brien'
 * }
 */
public final class SqlishPrinter {

	private SqlishPrinter() {
	}

	/**
	 * Formats a predicate recursively, adding parentheses around logical children.
	 * @param expr completed predicate, or null for an unrestricted match
	 * @return its diagnostic representation, or {@code (true)} for null
	 */
	public static String formatExpr(Expr expr) {
		if (expr == null)
			return "(true)";
		if (expr instanceof LogicExpr le)
			return formatLogic(le);
		if (expr instanceof CompareExpr ce)
			return formatCompare(ce);
		if (expr instanceof NotExpr ne)
			return "NOT (" + formatExpr(ne.getChild()) + ")";
		if (expr instanceof InExpr ie)
			return formatIn(ie);
		if (expr instanceof LikeExpr le)
			return formatLike(le);
		if (expr instanceof ExistsExpr ee)
			return "EXISTS(" + formatPath(ee.getPath()) + ")";
		if (expr instanceof IsNullExpr ne2)
			return formatPath(ne2.getPath()) + " IS NULL";
		return "(unknown)";
	}

	/**
	 * Formats a path reference with its root. For example, a path with segments
	 * {@code a}, {@code b}, and {@code [0]} renders as {@code value().a.b.[0]}.
	 *
	 * @param path the path to render
	 * @return the rendered path, or {@code (nullPath)} for a null path
	 */
	public static String formatPath(PathRef path) {
		if (path == null)
			return "(nullPath)";
		String root = (path.getRoot() == RootTarget.KEY) ? "key()" : "value()";
		List<String> segs = path.getSegments();
		if (segs == null || segs.isEmpty())
			return root;
		String tail = segs.stream().collect(Collectors.joining("."));
		return root + "." + tail;
	}

	/**
	 * Formats a tagged literal. Strings are quoted and integral doubles normally appear
	 * without a decimal suffix.
	 * @param lit initialized literal, or null
	 * @return its printable value, including {@code NULL} for a null reference or null literal
	 */
	public static String formatLiteral(Literal lit) {
		if (lit == null)
			return "NULL";
		return switch (lit.getType()) {
		case NULL -> "NULL";
		case BOOLEAN -> String.valueOf(lit.getBool());
		case NUMBER -> {
			Double n = lit.getNumber();
			yield (n == null) ? "NULL" : trimTrailingZeros(n);
		}
		case STRING -> "'" + escapeSingleQuotes(lit.getString()) + "'";
		};
	}

	private static String formatCompare(CompareExpr ce) {
		String op = switch (ce.getOp()) {
		case CMP_EQ -> "=";
		case CMP_NE -> "<>";
		case CMP_GT -> ">";
		case CMP_GTE -> ">=";
		case CMP_LT -> "<";
		case CMP_LTE -> "<=";
		default -> "?";
		};
		return formatPath(ce.getLeft()) + " " + op + " " + formatLiteral(ce.getRight());
	}

	private static String formatLogic(LogicExpr le) {
	    String join = (le.getOp() == Operator.LOGICAL_AND) ? " AND " : " OR ";
	    var kids = le.getChildren();
	    if (kids == null || kids.isEmpty()) return "(true)";
	    if (kids.size() == 1) return "(" + formatExpr(kids.get(0)) + ")";
	    return kids.stream().map(SqlishPrinter::formatExpr).map(s -> "(" + s + ")").collect(java.util.stream.Collectors.joining(join));
	}

	private static String formatIn(InExpr ie) {
		String left = formatPath(ie.getLeft());
		String right = ie.getCandidates() == null ? "()" : ie.getCandidates().stream().map(SqlishPrinter::formatLiteral).collect(Collectors.joining(", ", "(", ")"));
		return left + " IN " + right;
	}

	private static String formatLike(LikeExpr le) {
	    String op = switch (le.getOp()) {
	        case LIKE_CONTAINS    -> "CONTAINS";
	        case LIKE_STARTS_WITH -> "STARTS_WITH";
	        case LIKE_ENDS_WITH   -> "ENDS_WITH";
	        case LIKE_REGEX       -> "REGEX";
	        default -> "LIKE";
	    };
	    String cs = (le.getCaseSensitive() != null && !le.getCaseSensitive()) ? " /*ci*/" :
	                (le.getCaseSensitive() != null &&  le.getCaseSensitive()) ? " /*cs*/" : "";
	    return formatPath(le.getLeft()) + " " + op + " " + formatLiteral(Literal.ofString(le.getPattern())) + cs;
	}
	/**
	 * Renders clauses in list order, defaulting a missing direction to ascending.
	 * @param orderBy clauses, each non-null, or null for no ordering
	 * @return an empty string for no clauses, otherwise a clause beginning with a space
	 */
	public static String formatOrderBy(List<OrderBy> orderBy) {

		if (orderBy == null || orderBy.isEmpty())
			return "";
		Stream<String> stream = orderBy.stream()
				.map(ob -> {
					String p = formatPath(ob.getPath());
					String d = String.valueOf(ob.getDir() == null ? SortDir.ASC : ob.getDir());
					return p + " " + d;
				});
		String body = stream.collect(Collectors.joining(", "));
		return " ORDER BY " + body;
	}

	private static String escapeSingleQuotes(String s) {
		if (s == null)
			return "";
		return s.replace("'", "''");
	}

	private static String trimTrailingZeros(Double n) {
		String v = n.toString();
		if (v.contains("."))
			v = v.replaceAll("\\.0+$", "").replaceAll("(\\.\\d*?)0+$", "$1");
		return v;
	}
}
