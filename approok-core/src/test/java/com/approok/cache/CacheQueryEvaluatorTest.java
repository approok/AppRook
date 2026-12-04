package com.approok.cache;


import com.approok.cache.query.eval.CacheQueryEvaluator;
import com.approok.cache.query.eval.EvalResult;
import com.approok.cache.query.eval.ResultEntry;
import com.approok.cache.query.expr.CacheQuery;
import com.approok.cache.query.expr.Q;
import com.approok.cache.query.model.SortDir;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import static com.approok.cache.query.expr.Q.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Integration tests for CacheQueryEvaluator over a small in-memory dataset.
 * <p>
 * This test class verifies:
 * <ul>
 *   <li>Basic WHERE filtering on nested JsonObject fields.</li>
 *   <li>Wildcard VALUE paths (orders[].id, orders[].total).</li>
 *   <li>Pruned queries (array pruning based on WHERE).</li>
 *   <li>Aggregation queries (minBy / maxBy) combined with pruning.</li>
 *   <li>SQL-like pattern matching via Q.PathOperand.like().</li>
 *   <li>Match-all queries via CacheQuery.all().</li>
 * </ul>
 */
public class CacheQueryEvaluatorTest {

    private Map<Object, JsonObject> cache;
    private CacheQueryEvaluator< JsonObject> evaluator;

    @BeforeEach
    void setUp() {
        this.cache = new ConcurrentHashMap<>();
        this.evaluator = CacheQueryEvaluator.newInstance();

        // key = 100
        cache.put(100, new JsonObject()
                .put("customer", new JsonObject()
                        .put("id", "C-100")
                        .put("name", "ACME Ltd")
                        .put("age", 34))
                .put("orders", new JsonArray()
                        .add(new JsonObject().put("id", "O1").put("total", 150.0))
                        .add(new JsonObject().put("id", "O2").put("total", 90.0)))
                .put("meta", new JsonObject().put("deleted", null))
        );

        // key = 101 (under-age, empty orders)
        cache.put(101, new JsonObject()
                .put("customer", new JsonObject()
                        .put("id", "C-101")
                        .put("name", "Beta Inc")
                        .put("age", 17))
                .put("orders", new JsonArray())
                .put("meta", new JsonObject())
        );

        // key = 102
        cache.put(102, new JsonObject()
                .put("customer", new JsonObject()
                        .put("id", "C-102")
                        .put("name", "Gamma LLC")
                        .put("age", 29))
                .put("orders", new JsonArray()
                        .add(new JsonObject().put("id", "G1").put("total", 100.0))
                        .add(new JsonObject().put("id", "G1").put("total", 200.0))
                        .add(new JsonObject().put("id", "G2").put("total", 300.0)))
                .put("meta", new JsonObject())
        );
    }

    /**
     * Verifies a simple WHERE on a scalar nested field:
     * value().customer.age >= 18
     * <p>
     * Expected keys: 100, 102
     */
    @Test
    void testFilterAdults() {
        CacheQuery q = val("customer.age")
                .gte(18)
                .end();

        EvalResult< JsonObject> result = evaluator.evaluate(cache, q);

        assertEquals(2, result.getReturned(), "Expected two adult customers");

        Set<Object> keys = result.getEntries().stream()
                .map(ResultEntry::getKey)
                .collect(Collectors.toSet());

        assertTrue(keys.contains(100));
        assertTrue(keys.contains(102));
        assertFalse(keys.contains(101));
    }

    /**
     * Verifies pruning by orders[].id == "G2":
     * <ul>
     *   <li>Only key 102 should match.</li>
     *   <li>In the pruned result, orders array should contain exactly one element with id == "G2".</li>
     * </ul>
     */
    @Test
    void testPrunedOrdersById() {
        CacheQuery q = val("orders[].id")
                .eq("G2")
                .endPruned("orders");

        EvalResult< JsonObject> result = evaluator.evaluate(cache, q);  

        assertEquals(1, result.getReturned(), "Expected exactly one entry");
        ResultEntry< JsonObject> entry = result.getEntries().get(0);
        assertEquals(102, entry.getKey());

        JsonObject value = entry.getValue();
        JsonArray orders = value.getJsonArray("orders");
        assertNotNull(orders);
        assertEquals(1, orders.size(), "Pruned orders array must contain exactly one element");

        JsonObject order0 = orders.getJsonObject(0);
        assertEquals("G2", order0.getString("id"));
        assertEquals(300.0, order0.getDouble("total"));
    }

    /**
     * Verifies minBy over orders[].total combined with pruning.
     * <p>
     * WHERE: orders[].total > 0   (keys 100 and 102 match)
     * Aggregation: minBy("orders[].total")
     * <ul>
     *   <li>Key 100 has min total = 90.</li>
     *   <li>Key 102 has min total = 100.</li>
     *   <li>Global min is key 100.</li>
     *   <li>Pruning must keep only the order with total == 90 for key 100.</li>
     * </ul>
     */
    @Test
    void testMinByOrdersTotalWithPrune() {
        CacheQuery q = val("orders[].total")
                .gt(0)
                .endPruned("orders")
                .minBy("orders[].total");

        EvalResult< JsonObject> result = evaluator.evaluate(cache, q);

        assertEquals(1, result.getReturned(), "Expected exactly one entry for minBy");
        ResultEntry< JsonObject> entry = result.getEntries().get(0);
        assertEquals(100, entry.getKey());

        JsonObject value = entry.getValue();
        JsonArray orders = value.getJsonArray("orders");
        assertNotNull(orders);
        assertEquals(1, orders.size(), "Pruned orders must contain the single minimum total element");

        JsonObject order0 = orders.getJsonObject(0);
        assertEquals("O2", order0.getString("id"));
        assertEquals(90.0, order0.getDouble("total"));
    }

    /**
     * Verifies maxBy over orders[].total combined with pruning.
     * <p>
     * WHERE: orders[].total > 0   (keys 100 and 102 match)
     * Aggregation: maxBy("orders[].total")
     * <ul>
     *   <li>Key 100 has max total = 150.</li>
     *   <li>Key 102 has max total = 300.</li>
     *   <li>Global max is key 102.</li>
     *   <li>Pruning must keep only the order(s) with total == 300 for key 102.</li>
     * </ul>
     */
    @Test
    void testMaxByOrdersTotalWithPrune() {
        CacheQuery q = val("orders[].total")
                .gt(0)
                .endPruned("orders")
                .maxBy("orders[].total");

        EvalResult< JsonObject> result = evaluator.evaluate(cache, q);

        assertEquals(1, result.getReturned(), "Expected exactly one entry for maxBy");
        ResultEntry< JsonObject> entry = result.getEntries().get(0);
        assertEquals(102, entry.getKey());

        JsonObject value = entry.getValue();
        JsonArray orders = value.getJsonArray("orders");
        assertNotNull(orders);

        // All elements in pruned orders array must have total == 300.0
        assertTrue(orders.size() >= 1);
        for (int i = 0; i < orders.size(); i++) {
            JsonObject o = orders.getJsonObject(i);
            assertEquals(300.0, o.getDouble("total"));
        }
    }

    /**
     * Verifies SQL-like pattern matching using PathOperand.like().
     * <p>
     * WHERE: customer.name LIKE 'Gam%'
     * <ul>
     *   <li>Only "Gamma LLC" should match.</li>
     * </ul>
     */
    @Test
    void testSqlLikeOnCustomerName() {
        CacheQuery q = val("customer.name")
                .like("Gam%")
                .end();

        EvalResult< JsonObject> result = evaluator.evaluate(cache, q);

        assertEquals(1, result.getReturned(), "Expected exactly one entry for LIKE 'Gam%'");
        ResultEntry< JsonObject> entry = result.getEntries().get(0);
        assertEquals(102, entry.getKey());

        JsonObject value = entry.getValue();
        assertEquals("Gamma LLC", value.getJsonObject("customer").getString("name"));
    }

    /**
     * Verifies match-all query using CacheQuery.all()
     * combined with ORDER BY customer.age ASC and LIMIT 2.
     */
    @Test
    void testMatchAllWithOrderByAndLimit() {
        CacheQuery q = CacheQuery.all()
                .orderBy(Q.orderBy("customer.age", SortDir.ASC))
                .limit(2);

        EvalResult< JsonObject> result = evaluator.evaluate(cache, q);

        assertEquals(2, result.getReturned(), "Expected two youngest customers");

        // Youngest is age 17 (key 101), then 29 (key 102)
        assertEquals(101, result.getEntries().get(0).getKey());
        assertEquals(102, result.getEntries().get(1).getKey());
    }
}
