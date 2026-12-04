package com.approok.cache.query.eval;



import java.util.List;

import com.approok.cache.query.expr.*;
import com.approok.cache.query.model.PathRef;

/**
 * Evaluates an Expr tree against a single entry (key,value). Focuses on
 * short-circuit behavior and minimal boxing.
 */
final class ExprMatcher {

	boolean matches(Object key, Object value, Expr expr) {
		if (expr == null)
			return true;
		if (expr instanceof LogicExpr le)
			return matchLogic(key, value, le);
		if (expr instanceof CompareExpr ce)
			return matchCompare(key, value, ce);
		if (expr instanceof NotExpr ne)
			return !matches(key, value, ne.getChild());
		if (expr instanceof InExpr ie)
			return matchIn(key, value, ie);
		if (expr instanceof LikeExpr le)
			return matchLike(key, value, le);
		if (expr instanceof ExistsExpr ee)
			return resolve(key, value, ee.getPath()) != null;
		if (expr instanceof IsNullExpr nz)
			return resolve(key, value, nz.getPath()) == null;
		return false;
	}

	private boolean matchLogic(Object k, Object v, LogicExpr le) {
		List<Expr> kids = le.getChildren();
		if (kids == null || kids.isEmpty())
			return true;
		if (le.getOp() == Operator.LOGICAL_AND) {
			for (Expr e : kids)
				if (!matches(k, v, e))
					return false;
			return true;
		} else {
			for (Expr e : kids)
				if (matches(k, v, e))
					return true;
			return false;
		}
	}

	/**
	 * Evaluates a binary comparison. Supports wildcard paths (ANY semantics):
	 * if the left path resolves to multiple values (e.g., via "[]"), the predicate
	 * succeeds when at least one resolved value satisfies the comparison.
	 */
	private boolean matchCompare(Object k, Object v, CompareExpr ce) {
	    // Resolve left side (supports wildcards -> multiple values)
	    java.util.List<Object> leftVals =PathResolver.resolveAll(k, v, ce.getLeft());
	    if (leftVals.isEmpty()) return false;

	    // Normalize right side literal to a Java value
	    Object right = literalToJava(ce.getRight());

	    // ANY semantics across resolved left values
	    for (Object lv : leftVals) {
	        int cmp = compare(lv, right);
	        boolean ok = switch (ce.getOp()) {
	            case CMP_EQ  -> cmp == 0;
	            case CMP_NE  -> cmp != 0;
	            case CMP_GT  -> cmp > 0;
	            case CMP_GTE -> cmp >= 0;
	            case CMP_LT  -> cmp < 0;
	            case CMP_LTE -> cmp <= 0;
	            default      -> false;
	        };
	        if (ok) return true;
	    }
	    return false;
	}

	private boolean matchIn(Object k, Object v, InExpr ie) {
		List<Object> leftVals = PathResolver.resolveAll(k, v, ie.getLeft());
		if (leftVals.isEmpty() || ie.getCandidates() == null)
			return false;
		for (Object lv : leftVals) {
			for (Literal lit : ie.getCandidates()) {
				if (compare(lv, literalToJava(lit)) == 0)
					return true;
			}
		}
		return false;
	}

	private boolean matchLike(Object k, Object v, LikeExpr le) {
		List<Object> leftVals = PathResolver.resolveAll(k, v, le.getLeft());
		if (leftVals.isEmpty())
			return false;
		String p = le.getPattern() == null ? "" : le.getPattern();
		boolean csens = le.getCaseSensitive() != null && le.getCaseSensitive();
		for (Object lv : leftVals) {
			if (!(lv instanceof CharSequence cs))
				continue;
			String s = cs.toString();
			String pp = p;
			if (!csens) {
				s = s.toLowerCase();
				pp = pp.toLowerCase();
			}
			boolean ok = switch (le.getOp()) {
			case LIKE_CONTAINS -> s.contains(pp);
			case LIKE_STARTS_WITH -> s.startsWith(pp);
			case LIKE_ENDS_WITH -> s.endsWith(pp);
			case LIKE_REGEX -> s.matches(pp);
			default -> false;
			};
			if (ok)
				return true; // ANY
		}
		return false;
	}

	// EXISTS: true if any resolved non-null value exists
	// IS_NULL: true if any resolved value is null; if path doesn't resolve at all
	// -> false
	boolean matches(Object k, Object v, ExistsExpr ee) {
		return !PathResolver.resolveAll(k, v, ee.getPath()).isEmpty();
	}

	boolean matches(Object k, Object v, IsNullExpr nz) {
		List<Object> vals = PathResolver.resolveAll(k, v, nz.getPath());
		if (vals.isEmpty())
			return false;
		for (Object o : vals)
			if (o == null)
				return true;
		return false;
	}

	private Object resolve(Object k, Object v, PathRef p) {
		return PathResolver.resolve(k, v, p);
	}

	private static Object literalToJava(Literal l) {
		if (l == null)
			return null;
		return switch (l.getType()) {
		case NULL -> null;
		case BOOLEAN -> l.getBool();
		case NUMBER -> l.getNumber();
		case STRING -> l.getString();
		};
	}

	/**
	 * Null-safe, type-tolerant comparison. Numbers are compared by double value.
	 * Strings by lexicographic order. Booleans place {@code false} before {@code true}. Fallback uses
	 * toString().
	 */
	@SuppressWarnings({ "unchecked" })
	private static int compare(Object a, Object b) {
		if (a == b)
			return 0;
		if (a == null)
			return (b == null) ? 0 : -1;
		if (b == null)
			return 1;

		if (a instanceof Number na && b instanceof Number nb) {
			double da = na.doubleValue(), db = nb.doubleValue();
			return Double.compare(da, db);
		}
		if (a instanceof String sa && b instanceof String sb) {
			return sa.compareTo(sb);
		}
		if (a instanceof Boolean ba && b instanceof Boolean bb) {
			return Boolean.compare(ba, bb);
		}
		if (a instanceof Comparable ca && a.getClass().isInstance(b)) {
			return ca.compareTo(b);
		}
		// last resort: string compare
		return String.valueOf(a).compareTo(String.valueOf(b));
	}
}
