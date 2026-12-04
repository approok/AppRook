/**
 * Evaluates row queries and scalar counts on a supplied store. Build a descriptor
 * with the expression API, then choose the evaluator that returns the desired result.
 * {@snippet :
 * import java.util.Map;
 * import com.approok.cache.query.eval.CacheQueryEvaluator;
 * import com.approok.cache.query.expr.Q;
 *
 * Map<Object, Integer> store = Map.of("a", 25, "b", 5);
 * var result = new CacheQueryEvaluator<Integer>().evaluate(store, Q.val().gt(10).end());
 * Object matchingKey = result.getEntries().getFirst().getKey();
 * }
 */
package com.approok.cache.query.eval;
