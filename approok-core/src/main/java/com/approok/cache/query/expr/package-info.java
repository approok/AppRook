/**
 * Build cache queries by choosing a key or value path with {@link com.approok.cache.query.expr.Q},
 * applying a predicate, then calling {@link com.approok.cache.query.expr.Expr#end()}.
 * Use the resulting descriptor with the cache row query API, or add a count operation
 * and pass it to the scalar aggregate API.
 * {@snippet :
 * import com.approok.cache.query.expr.CacheQuery;
 * import com.approok.cache.query.expr.Q;
 * import com.approok.cache.query.model.SortDir;
 *
 * CacheQuery rows = Q.val("orders[].status").eq("open").end()
 *         .orderBy(Q.orderBy("customer.age", SortDir.DESC)).limit(10);
 * CacheQuery count = Q.val("status").eq("open").end().countDistinct("customer.id");
 * }
 */
package com.approok.cache.query.expr;
