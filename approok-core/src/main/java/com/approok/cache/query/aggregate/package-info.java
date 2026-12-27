/**
 * Scalar counts over entries on one cache store. Build a count descriptor, set work
 * limits, and check the asynchronous outcome before reading its value.
 * {@snippet :
 * import com.approok.cache.AppRookCache;
 * import com.approok.cache.query.aggregate.AggregateLimits;
 * import com.approok.cache.query.aggregate.AggregateOptions;
 * import com.approok.cache.query.expr.Q;
 *
 * static void countOpenOrders(AppRookCache<?> cache) {
 *     var query = Q.val("status").eq("open").end().countDistinct("customerId");
 *     var options = new AggregateOptions().setLimits(
 *             new AggregateLimits().setMaxScannedEntries(10_000));
 *     cache.aggregate(query, options, outcome -> {
 *         if (outcome.succeeded()) {
 *             System.out.println(outcome.result().value());
 *         } else {
 *             System.err.println(outcome.cause());
 *         }
 *     });
 * }
 * }
 */
package com.approok.cache.query.aggregate;
