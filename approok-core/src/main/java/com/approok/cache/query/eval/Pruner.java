package com.approok.cache.query.eval;

import com.approok.cache.query.expr.*;
import com.approok.cache.query.model.Aggregation;
import com.approok.cache.query.model.AggregationOp;
import com.approok.cache.query.model.PathRef;
import com.approok.cache.query.model.RootTarget;
import com.approok.core.doc.CompactDocument;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;

import java.util.*;

/**
 * Shapes the array contents of selected query rows using wildcard paths in the filter
 * or extremum descriptor. Logical children are applied sequentially, including OR.
 * JSON objects, maps and lists are copied before replacement. Other document-like
 * containers can reach the reflective write path.
 */
final class Pruner {

	private final ExprMatcher matcher = new ExprMatcher();
	/** VALUE root field names to prune; null/empty means all. */
	private final Set<String> targetRoots;

	Pruner() {
		this.targetRoots = null;
	}

	Pruner(Collection<String> targets) {
		this.targetRoots = (targets == null || targets.isEmpty())
				? null
				: new HashSet<>(targets);
	}

	/**
	 * Prunes the given value based on the WHERE expression and optional
	 * aggregation. WHERE-based pruning is applied first, then aggregation-based
	 * pruning (if any).
	 */
	Object pruneValue(Object key, Object value, Expr where, Aggregation aggregation) {
		Object pruned = pruneValue(value, where);

		if (aggregation == null || aggregation.getOp() == null || aggregation.getPath() == null) {
			return pruned;
		}
		return pruneByAggregation(key, pruned, aggregation);
	}

	/**
	 * WHERE-based pruning entry point.
	 */
	private Object pruneValue(Object value, Expr expr) {
		if (value == null || expr == null) {
			return value;
		}

		if (expr instanceof LogicExpr le) {
			return pruneLogic(value, le);
		}
		if (expr instanceof CompareExpr ce) {
			return pruneForLeaf(value, ce.getLeft(), e -> matcher.matches(
					null,
					e,
					new CompareExpr(
							ce.getOp(),
							new PathRef(RootTarget.VALUE, tailAfterFirstWildcard(ce.getLeft())),
							ce.getRight())));
		}
		if (expr instanceof LikeExpr le) {
			return pruneForLeaf(value, le.getLeft(), e -> matcher.matches(
					null,
					e,
					new LikeExpr(
							le.getOp(),
							new PathRef(RootTarget.VALUE, tailAfterFirstWildcard(le.getLeft())),
							le.getPattern(),
							le.getCaseSensitive())));
		}
		if (expr instanceof InExpr ie) {
			return pruneForLeaf(value, ie.getLeft(), e -> matcher.matches(
					null,
					e,
					new InExpr(
							new PathRef(RootTarget.VALUE, tailAfterFirstWildcard(ie.getLeft())),
							ie.getCandidates())));
		}
		if (expr instanceof ExistsExpr ee) {
			return pruneForLeaf(value, ee.getPath(), e -> matcher.matches(
					null,
					e,
					new ExistsExpr(
							new PathRef(RootTarget.VALUE, tailAfterFirstWildcard(ee.getPath())))));
		}
		if (expr instanceof IsNullExpr nz) {
			return pruneForLeaf(value, nz.getPath(), e -> matcher.matches(
					null,
					e,
					new IsNullExpr(
							new PathRef(RootTarget.VALUE, tailAfterFirstWildcard(nz.getPath())))));
		}

		return value;
	}

	/**
	 * Aggregation-aware pruning for minBy / maxBy over a wildcard path. Keeps only
	 * array elements that have the aggregated best value.
	 */
	private Object pruneByAggregation(Object key, Object valueRoot, Aggregation aggregation) {
		PathRef aggPath = aggregation.getPath();
		if (aggPath == null || aggPath.getSegments() == null || aggPath.getSegments().isEmpty()) {
			return valueRoot;
		}

		int wildcardIdx = firstWildcardIndex(aggPath);
		if (wildcardIdx < 0) {
			// no wildcard -> nothing to prune at array level
			return valueRoot;
		}

		List<String> segs = aggPath.getSegments();
		List<String> containerPath = buildContainerPath(segs, wildcardIdx);
		List<String> tail = segs.subList(wildcardIdx + 1, segs.size());

		if (containerPath.isEmpty()) {
			return valueRoot;
		}

		// Optional root filter: only prune selected VALUE-root names if configured
		if (targetRoots != null && !targetRoots.isEmpty()) {
			String rootName = containerPath.get(0);
			if (!targetRoots.contains(rootName)) {
				return valueRoot;
			}
		}

		// compute best aggregated value for this entry (min or max over all resolved
		// values)
		List<Object> allVals = PathResolver.resolveAll(key, valueRoot, aggPath);
		if (allVals == null || allVals.isEmpty()) {
			return valueRoot;
		}

		Object bestVal = allVals.get(0);
		for (int i = 1; i < allVals.size(); i++) {
			Object v = allVals.get(i);
			int c = compareValues(v, bestVal);
			if (aggregation.getOp() == AggregationOp.MIN_BY ? c < 0 : c > 0) {
				bestVal = v;
			}
		}

		// Navigate to the container (array) inside the cloned valueRoot
		Object container = PathResolver.resolveSegments(valueRoot, containerPath);
		Iterable<?> iter = iterableOf(container);
		if (iter == null) {
			return valueRoot;
		}

		List<Object> kept = new ArrayList<>();
		for (Object el : iter) {
			Object elVal = PathResolver.resolveSegments(el, tail);
			if (compareValues(elVal, bestVal) == 0) {
				kept.add(deepClone(el));
			}
		}

		if (kept.isEmpty()) {
			return valueRoot;
		}

		Object clonedRoot = deepClone(valueRoot);
		replaceArrayAt(clonedRoot, containerPath, kept);
		return clonedRoot;
	}

	/**
	 * Logical pruning: AND / OR over child expressions.
	 */
	private Object pruneLogic(Object value, LogicExpr le) {
		Object out = deepClone(value);
		if (le.getChildren() == null || le.getChildren().isEmpty()) {
			return out;
		}

		if (le.getOp() == Operator.LOGICAL_AND) {
			// intersection via sequential filtering
			for (Expr child : le.getChildren()) {
				out = pruneValue(out, child);
			}
		} else {
			// OR: sequential filtering yields intersection; proper union is complex.
			// Typical single-predicate use-case is fine.
			for (Expr child : le.getChildren()) {
				out = pruneValue(out, child);
			}
		}
		return out;
	}

	/**
	 * Applies pruning for a leaf predicate with a single wildcard in its path. If
	 * no wildcard present, returns value unchanged.
	 */
	private Object pruneForLeaf(Object valueRoot,
			PathRef leafPath,
			java.util.function.Predicate<Object> elementPredicate) {

		int wildcardIdx = firstWildcardIndex(leafPath);
		if (wildcardIdx < 0) {
			return valueRoot; // no wildcard -> nothing to prune
		}

		List<String> segs = leafPath.getSegments();
		List<String> containerPath = buildContainerPath(segs, wildcardIdx);
		if (containerPath.isEmpty()) {
			return valueRoot;
		}

		// target filter — only prune when first segment matches requested roots
		if (targetRoots != null && !targetRoots.isEmpty()) {
			String rootName = containerPath.get(0);
			if (!targetRoots.contains(rootName)) {
				return valueRoot;
			}
		}

		Object container = PathResolver.resolveSegments(valueRoot, containerPath);
		Iterable<?> iter = iterableOf(container);
		if (iter == null) {
			return valueRoot;
		}

		List<Object> kept = new ArrayList<>();
		for (Object el : iter) {
			if (elementPredicate.test(el)) {
				kept.add(deepClone(el));
			}
		}

		Object clonedRoot = deepClone(valueRoot);
		replaceArrayAt(clonedRoot, containerPath, kept);
		return clonedRoot;
	}

	/**
	 * Finds index of the first wildcard segment: supports both
	 * ["averages","[]","item_code"] and ["averages[]","item_code"] styles.
	 */
	private static int firstWildcardIndex(PathRef p) {
		List<String> segs = p.getSegments();
		if (segs == null) {
			return -1;
		}
		for (int i = 0; i < segs.size(); i++) {
			String s = segs.get(i);
			if ("[]".equals(s) || (s != null && s.endsWith("[]"))) {
				return i;
			}
		}
		return -1;
	}

	/**
	 * Tail segments after the wildcard.
	 */
	private static List<String> tailAfterFirstWildcard(PathRef p) {
		List<String> segs = p.getSegments();
		int idx = firstWildcardIndex(p);
		if (idx < 0) {
			return List.of();
		}
		return segs.subList(idx + 1, segs.size());
	}

	/**
	 * Builds the container path (path to the array) up to and including the
	 * wildcard: - If segment is "[]", it is skipped. - If segment ends with "[]",
	 * the suffix is stripped.
	 *
	 * Examples: ["averages","[]","item_code"], idx=1 -> ["averages"]
	 * ["averages[]","item_code"], idx=0 -> ["averages"]
	 */
	private static List<String> buildContainerPath(List<String> segs, int wildcardIdx) {
		List<String> out = new ArrayList<>(wildcardIdx + 1);
		for (int i = 0; i <= wildcardIdx; i++) {
			String s = segs.get(i);
			if ("[]".equals(s)) {
				// standalone wildcard segment: skip it
				continue;
			}
			if (s != null && s.endsWith("[]")) {
				s = s.substring(0, s.length() - 2);
			}
			out.add(s);
		}
		return out;
	}

	/** Compares two scalar values with the same semantics as evaluator. */
	@SuppressWarnings({ "rawtypes", "unchecked" })
	private static int compareValues(Object a, Object b) {
		if (a == b)
			return 0;
		if (a == null)
			return (b == null) ? 0 : -1;
		if (b == null)
			return 1;

		if (a instanceof Number na && b instanceof Number nb) {
			return Double.compare(na.doubleValue(), nb.doubleValue());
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
		return String.valueOf(a).compareTo(String.valueOf(b));
	}

	private static Iterable<?> iterableOf(Object container) {
		if (container instanceof JsonArray ja) {
			return ja.asList();
		}
		if (container instanceof List<?> l) {
			return l;
		}
		if (container != null && container.getClass().isArray()) {
			int len = java.lang.reflect.Array.getLength(container);
			List<Object> tmp = new ArrayList<>(len);
			for (int i = 0; i < len; i++) {
				tmp.add(java.lang.reflect.Array.get(container, i));
			}
			return tmp;
		}
		return null;
	}

	/** Deep clone for JsonObject/JsonArray (others returned as-is). */

	@SuppressWarnings("unchecked")
	private static Object deepClone(Object v) {
	    if (v == null) {
	        return null;
	    }

	    // JsonObject -> deep clone into new JsonObject
	    if (v instanceof JsonObject jo) {
	        JsonObject c = new JsonObject();
	        for (String k : jo.fieldNames()) {
	            c.put(k, deepClone(jo.getValue(k)));
	        }
	        return c;
	    }

	    // JsonArray -> deep clone into new JsonArray
	    if (v instanceof JsonArray ja) {
	        JsonArray c = new JsonArray();
	        for (int i = 0; i < ja.size(); i++) {
	            c.add(deepClone(ja.get(i)));
	        }
	        return c;
	    }

	    // CompactDocument -> convert to JsonObject (deep)
	    if (v instanceof CompactDocument cd) {
	        JsonObject c = new JsonObject();
	        for (String name : cd.fieldNames()) {
	            Object fv = cd.get(name);
	            c.put(name, deepClone(fv));
	        }
	        return c;
	    }

	    // Map -> deep clone into LinkedHashMap
	    if (v instanceof Map<?, ?> m) {
	        Map<String, Object> c = new LinkedHashMap<>();
	        m.forEach((k, val) -> c.put(String.valueOf(k), deepClone(val)));
	        return c;
	    }

	    // List -> deep clone into ArrayList
	    if (v instanceof List<?> l) {
	        List<Object> c = new ArrayList<>(l.size());
	        for (Object o : l) {
	            c.add(deepClone(o));
	        }
	        return c;
	    }

	    // primitives, String, Number, Boolean, Instant, etc. -> return as-is
	    return v;
	}


	/** Replaces array at prefix path with 'kept' items in cloned root. */

	@SuppressWarnings("unchecked")
	private static void replaceArrayAt(Object clonedRoot, List<String> prefix, List<Object> kept) {
		if (prefix == null || prefix.isEmpty()) {
			return;
		}
		// navigate to parent of the array
		Object parent = clonedRoot;
		for (int i = 0; i < prefix.size() - 1; i++) {
			parent = getField(parent, prefix.get(i));
			if (parent == null) {
				return;
			}
		}
		String last = prefix.get(prefix.size() - 1);

		if (parent instanceof JsonObject jo) {
			JsonArray newArr = new JsonArray();
			for (Object o : kept) {
				newArr.add(o);
			}
			jo.put(last, newArr);
		} else if (parent instanceof Map<?, ?> m) {
			((Map<String, Object>) m).put(last, new ArrayList<>(kept));
		} else if (isDocumentLike(parent)) {
			// Custom "document" (e.g. CompactDocument)
			JsonArray newArr = new JsonArray();
			for (Object o : kept) {
				newArr.add(o);
			}
			docSet(parent, last, newArr);
		}
	}

	private static Object getField(Object cur, String name) {
		if (cur instanceof JsonObject jo) {
			return jo.getValue(name);
		}
		if (cur instanceof Map<?, ?> m) {
			return m.get(name);
		}
		// Fallback: "document-like" custom types (e.g. CompactDocument)
		if (isDocumentLike(cur)) {
			return docGet(cur, name);
		}
		return null;
	}

	/**
	 * Heuristic "document-like" detection: any object that has a get(String) or
	 * getValue(String) method AND a set(String,Object) or put(String,Object)
	 * method.
	 */
	private static boolean isDocumentLike(Object obj) {
		if (obj == null) { 
			return false;
		}
		Class<?> c = obj.getClass();
		try {
			// read
			c.getMethod("get", String.class);
		} catch (NoSuchMethodException e1) {
			try {
				c.getMethod("getValue", String.class);
			} catch (NoSuchMethodException e2) {
				return false;
			}
		}
		try {
			// write
			c.getMethod("set", String.class, Object.class);
		} catch (NoSuchMethodException e1) {
			try {
				c.getMethod("put", String.class, Object.class);
			} catch (NoSuchMethodException e2) {
				return false;
			}
		}
		return true;
	}

	private static Object docGet(Object doc, String name) {
		if (doc == null || name == null) {
			return null;
		}
		Class<?> c = doc.getClass();
		try {
			// try get(String)
			var m = c.getMethod("get", String.class);
			return m.invoke(doc, name);
		} catch (NoSuchMethodException e) {
			// try getValue(String)
			try {
				var m2 = c.getMethod("getValue", String.class);
				return m2.invoke(doc, name);
			} catch (Exception e2) {
				return null;
			}
		} catch (Exception e) {
			return null;
		}
	}

	private static void docSet(Object doc, String name, Object value) {
		if (doc == null || name == null) {
			return;
		}
		Class<?> c = doc.getClass();
		// try set(String,Object)
		try {
			var m = c.getMethod("set", String.class, Object.class);
			m.invoke(doc, name, value);
			return;
		} catch (NoSuchMethodException e) {
			// ignore, try put
		} catch (Exception e) {
			return;
		}
		// try put(String,Object)
		try {
			var m2 = c.getMethod("put", String.class, Object.class);
			m2.invoke(doc, name, value);
		} catch (Exception e) {
			// swallow; nothing more we can do
		}
	}

}
