package com.approok.cache.query.eval;

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import com.approok.cache.query.expr.CacheQuery;
import com.approok.cache.query.expr.Expr;
import com.approok.cache.query.model.Aggregation;
import com.approok.cache.query.model.AggregationOp;
import com.approok.cache.query.model.OrderBy;
import com.approok.cache.query.model.PathRef;
import com.approok.cache.query.model.SortDir;
import com.approok.core.doc.CompactDocument;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;

/**
 * Evaluates a row query synchronously against one map. Use this directly for an in-memory
 * store, or let the cache API route the request. Filtering precedes paging. An extremum
 * selects at most one matching entry, and optional pruning shapes returned values.
 * Keep the query and input store stable during evaluation.
 * @param <V> input value type
 */
public final class CacheQueryEvaluator<V> {

	private final ExprMatcher matcher = new ExprMatcher();

	/** Creates a cache query evaluator with default field values. */
	public CacheQueryEvaluator() {
	}

	/**
	 * Creates an evaluator for the value type.
	 * @param <V> input value type
	 * @return the evaluator
	 */
	public static <V> CacheQueryEvaluator<V> newInstance() {
		return new CacheQueryEvaluator<>();
	}



	// --------------------------------------------------------
	// Main evaluation logic (existing code + normalization)
	// --------------------------------------------------------

	/**
	 * Scans matching entries, then applies row selection and optional pruning. With no order,
	 * an ordinary limited query may stop as soon as its page is full.
	 * @param map store to scan
	 * @param query row descriptor, or null for an unrestricted scan
	 * @return selected rows and metrics from this evaluation
	 * @throws IllegalArgumentException for a scalar aggregate descriptor
	 */
	public EvalResult<V> evaluate(Map<Object, V> map, CacheQuery query) {
        if (query != null && query.getAggregation() != null && query.getAggregation().getOp() != null
                && query.getAggregation().getOp().isScalar())
            throw new IllegalArgumentException("Scalar aggregation requires AppRookCache.aggregate");
	    final long startedAtMillis = System.currentTimeMillis();
	    final long t0 = System.nanoTime();

	    Expr where = query == null ? null : query.getWhere();
	    List<OrderBy> orderBys = query == null ? null : query.getOrderBy();
	    Integer limit = query == null ? null : query.getLimit();
	    Integer offset = query == null ? null : query.getOffset();
	    boolean wantPrune = query != null && Boolean.TRUE.equals(query.getPruneMatches());
	    Aggregation aggregation = query == null ? null : query.getAggregation();
	    boolean hasAgg = aggregation != null && aggregation.getOp() != null && aggregation.getPath() != null;

	    boolean ordered = !hasAgg && orderBys != null && !orderBys.isEmpty();

	    long scanned = 0L;
	    long matched = 0L;
	    final List<Map.Entry<Object, V>> workingRows;

	    // 🔹 Core scan loops: matcher her zaman normalizeValue üstünden çalışıyor
	    if (hasAgg) {
	        PathRef aggPath = aggregation.getPath();
	        AggregationOp op = aggregation.getOp();

	        Map.Entry<Object, V> bestEntry = null;
	        Object bestAggVal = null;

	        for (var e : map.entrySet()) {
	            scanned++;
	            Object val = e.getValue();
	            if (!matcher.matches(e.getKey(), val, where)) {
	                continue;
	            }
	            matched++;

	            Object currentAggVal = aggregateValueForEntry(e.getKey(), val, aggPath, op);
	            if (bestEntry == null) {
	                bestEntry = e;
	                bestAggVal = currentAggVal;
	            } else {
	                int c = compareObjects(currentAggVal, bestAggVal);
	                boolean takeCurrent = (op == AggregationOp.MIN_BY) ? (c < 0) : (c > 0);
	                if (takeCurrent) {
	                    bestEntry = e;
	                    bestAggVal = currentAggVal;
	                }
	            }
	        }

	        workingRows = bestEntry != null
	                ? List.of(bestEntry)
	                : List.of();

	    } else if (!ordered) {
	        int off = offset == null ? 0 : Math.max(0, offset);
	        int lim = limit == null ? Integer.MAX_VALUE : Math.max(0, limit);
	        ArrayList<Map.Entry<Object, V>> out = new ArrayList<>(Math.min(lim, 1024));

	        if (lim > 0) {
	            int skipped = 0;
	            for (var e : map.entrySet()) {
	                scanned++;
	                Object val = e.getValue();
	                if (!matcher.matches(e.getKey(), val, where)) {
	                    continue;
	                }
	                matched++;
	                if (skipped < off) {
	                    skipped++;
	                    continue;
	                }
	                out.add(e);
	                if (out.size() >= lim) {
	                    break;
	                }
	            }
	        } else {
	            for (var e : map.entrySet()) {
	                scanned++;
	            }
	        }
	        workingRows = out;

	    } else {
	        int need = computeCapacity(limit, offset);
	        Comparator<Map.Entry<Object, V>> cmp = buildComparator(orderBys);

	        if (need > 0) {
	            BoundedSorter<Map.Entry<Object, V>> sorter = new BoundedSorter<>(need, cmp);
	            for (var e : map.entrySet()) {
	                scanned++;
	                Object val = e.getValue();
	                if (matcher.matches(e.getKey(), val, where)) {
	                    matched++;
	                    sorter.offer(e);
	                }
	            }
	            List<Map.Entry<Object, V>> sorted = sorter.toSortedList();
	            workingRows = slice(sorted, limit, offset);
	        } else {
	            ArrayList<Map.Entry<Object, V>> all = new ArrayList<>(Math.max(16, map.size()));
	            for (var e : map.entrySet()) {
	                scanned++;
	                Object val = e.getValue();
	                if (matcher.matches(e.getKey(), val, where)) {
	                    matched++;
	                    all.add(e);
	                }
	            }
	            all.sort(cmp);
	            workingRows = slice(all, limit, offset);
	        }
	    }

	    // 🔹 Pruning
	    List<Map.Entry<Object, V>> postPruneRows;
	    if (wantPrune) {
	        Pruner pruner = (query.getPruneTargets() == null || query.getPruneTargets().isEmpty())
	                ? new Pruner()
	                : new Pruner(query.getPruneTargets());
	        ArrayList<Map.Entry<Object, V>> pruned = new ArrayList<>(workingRows.size());
	        for (var e : workingRows) {
	            Object pv = pruner.pruneValue(e.getKey(), e.getValue(), where, aggregation);
	            @SuppressWarnings("unchecked")
	            V casted = (V) pv;
	            pruned.add(new AbstractMap.SimpleImmutableEntry<>(e.getKey(), casted));
	        }
	        postPruneRows = pruned;
	    } else {
	        postPruneRows = workingRows;
	    }

	
	    List<ResultEntry<V>> dtoEntries = new ArrayList<>(postPruneRows.size());
	    for (var e : postPruneRows) {
	        Object norm = normalizeResultValue(e.getValue());
	        @SuppressWarnings("unchecked")
	        V casted = (V) norm;
	        dtoEntries.add(new ResultEntry<>(e.getKey(), casted));
	    }

	    long duration = System.nanoTime() - t0;

	    return new EvalResult<>(
	            dtoEntries,
	            map.size(),
	            scanned,
	            matched,
	            ordered,
	            wantPrune,
	            limit,
	            offset,
	            startedAtMillis,
	            duration);
	}


	/*
	 * ------------------------------------------------- Internal helpers
	 * -------------------------------------------------
	 */

	/**
	 * Aggregates all values resolved by the aggregation path for a single entry
	 * into a single scalar according to the aggregation operation (MIN_BY /
	 * MAX_BY).
	 *
	 * @param key   entry key
	 * @param value entry value
	 * @param path  aggregation path
	 * @param op    aggregation operation
	 * @return per-entry aggregated value (min or max), or null if no values
	 */
	private Object aggregateValueForEntry(Object key, Object value, PathRef path, AggregationOp op) {
		Object valNorm = value;
		List<Object> vals = PathResolver.resolveAll(key, valNorm, path);
		if (vals == null || vals.isEmpty())
			return null;
		Object best = vals.get(0);
		for (int i = 1; i < vals.size(); i++) {
			Object v = vals.get(i);
			int c = compareObjects(v, best);
			boolean takeCurrent = (op == AggregationOp.MIN_BY) ? (c < 0) : (c > 0);
			if (takeCurrent)
				best = v;
		}
		return best;
	}

	/**
	 * Returns a sliced view over a sorted list using LIMIT/OFFSET semantics.
	 *
	 * @param sorted sorted list
	 * @param limit  limit (nullable)
	 * @param offset offset (nullable)
	 * @param <T>    element type
	 * @return sliced view
	 */
	private static <T> List<T> slice(List<T> sorted, Integer limit, Integer offset) {
		int off = offset == null ? 0 : Math.max(0, offset);
		if (off >= sorted.size())
			return List.of();
		int to = (limit == null) ? sorted.size() : Math.min(sorted.size(), off + Math.max(0, limit));
		return sorted.subList(off, to);
	}

	/**
	 * Computes bounded sorter capacity based on LIMIT/OFFSET.
	 *
	 * @param limit  limit
	 * @param offset offset
	 * @return required capacity (offset + limit) or 0 if unbounded
	 */
	private static int computeCapacity(Integer limit, Integer offset) {
		if (limit == null)
			return 0;
		int off = offset == null ? 0 : Math.max(0, offset);
		int lim = Math.max(0, limit);
		long cap = (long) off + (long) lim;
		return cap > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) cap;
	}

	/**
	 * Builds a comparator chain for ORDER BY clauses.
	 *
	 * @param orderBys order by descriptors
	 * @return comparator for Map entries
	 */
	private Comparator<Map.Entry<Object, V>> buildComparator(List<OrderBy> orderBys) {
		Comparator<Map.Entry<Object, V>> cmp = (a, b) -> 0;
		if (orderBys == null)
			return cmp;
		for (OrderBy ob : orderBys) {
			PathRef p = ob.getPath();
			boolean desc = ob.getDir() == SortDir.DESC;
			Comparator<Map.Entry<Object, V>> c = Comparator.comparing(
					(Function<Map.Entry<Object, V>, Object>) e -> PathResolver.resolve(e.getKey(), e.getValue(), p),
					CacheQueryEvaluator::compareObjects);
			if (desc)
				c = c.reversed();
			cmp = cmp.thenComparing(c);
		}
		return cmp;
	}

	/**
	 * Null-safe generic comparison for ORDER BY and aggregation.
	 * <ul>
	 * <li>Numbers are compared by double value.</li>
	 * <li>Strings by lexicographic order.</li>
	 * <li>Booleans by {@code false < true}.</li>
	 * <li>If both are Comparable of same runtime type, use natural order.</li>
	 * <li>Fallback: compare string representations.</li>
	 * </ul>
	 *
	 * @param a first value
	 * @param b second value
	 * @return comparison result
	 */
	@SuppressWarnings({ "unchecked" })
	private static int compareObjects(Object a, Object b) {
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
	
	/**
	 * Normalizes result values returned to callers.
	 * <p>
	 * Responsibilities:
	 * <ul>
	 *   <li>If value is {@link CompactDocument}, converts it into a {@link JsonObject} recursively.</li>
	 *   <li>If value is a {@link JsonArray}, normalizes each element (e.g. nested CompactDocument).</li>
	 *   <li>If value is a {@link java.util.List} or Java array, wraps into a {@link JsonArray} and normalizes items.</li>
	 *   <li>{@link JsonObject} is returned as-is (but its nested CompactDocuments are assumed to be
	 *       already normalized by the pruner / deepClone).</li>
	 * </ul>
	 *
	 * @param value cache entry value
	 * @return the normalize result value result
	 */

	public Object normalizeResultValue(Object value) {
	    if (value == null) {
	        return null;
	    }

	    // JsonObject -> keep as-is (we already deepClone/normalize its children in pruner)
	    if (value instanceof JsonObject) {
	        return value;
	    }

	    // JsonArray -> normalize each element
	    if (value instanceof JsonArray ja) {
	        JsonArray out = new JsonArray();
	        for (int i = 0; i < ja.size(); i++) {
	            Object el = ja.get(i);
	            out.add(normalizeResultValue(el));
	        }
	        return out;
	    }

	    // CompactDocument -> JsonObject (recursive)
	    if (value instanceof CompactDocument cd) {
	        JsonObject jo = new JsonObject();
	        for (String name : cd.fieldNames()) {
	            Object fv = cd.get(name);
	            jo.put(name, normalizeResultValue(fv));
	        }
	        return jo;
	    }

	    // List -> JsonArray, normalize each element
	    if (value instanceof java.util.List<?> list) {
	        JsonArray arr = new JsonArray();
	        for (Object el : list) {
	            arr.add(normalizeResultValue(el));
	        }
	        return arr;
	    }

	    // Java array -> JsonArray, normalize each element
	    if (value.getClass().isArray()) {
	        int len = java.lang.reflect.Array.getLength(value);
	        JsonArray arr = new JsonArray();
	        for (int i = 0; i < len; i++) {
	            Object el = java.lang.reflect.Array.get(value, i);
	            arr.add(normalizeResultValue(el));
	        }
	        return arr;
	    }

	    // primitives, String, Number, Boolean, etc.
	    return value;
	}

}
