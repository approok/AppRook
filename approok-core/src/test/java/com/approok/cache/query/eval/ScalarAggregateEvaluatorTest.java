package com.approok.cache.query.eval;

import com.approok.cache.query.aggregate.*;
import com.approok.cache.query.expr.*;
import com.approok.cache.query.model.*;
import com.approok.core.doc.CompactDocumentFactory;
import com.approok.core.json.JsonObject;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import static com.approok.cache.query.expr.Q.*;
import static com.approok.cache.query.aggregate.AggregateException.Code.*;
import static org.junit.jupiter.api.Assertions.*;

class ScalarAggregateEvaluatorTest {
    private final ScalarAggregateEvaluator evaluator = new ScalarAggregateEvaluator();
    private Map<Object, Object> rows(Object... ids) {
        Map<Object, Object> rows = new LinkedHashMap<>();
        for (int i = 0; i < ids.length; i++) rows.put(i, new JsonObject().put("personId", ids[i]));
        return rows;
    }
    private long count(Map<Object, Object> rows, CacheQuery query) {
        return evaluator.evaluate(rows, query, new AggregateLimits());
    }
    private void fails(AggregateException.Code code, Runnable action) {
        assertEquals(code, assertThrows(AggregateException.class, action::run).getCode());
    }

    @Test void allFieldAndDistinctHaveDifferentNullAndDuplicateSemantics() {
        var data = rows("P1", "P1", "P2", null);
        data.put("missing", new JsonObject());
        assertEquals(5, count(data, CacheQuery.all().count()));
        assertEquals(3, count(data, CacheQuery.all().count("personId")));
        assertEquals(2, count(data, CacheQuery.all().countDistinct("personId")));
        assertEquals(0, count(Map.of(), CacheQuery.all().countDistinct("personId")));
        assertEquals(0, count(data, key().eq("absent").end().count()));
    }

    @Test void scopeGenerationAndNullableDayFilterWorkOnCompactStoreValues() {
        Map<Object, Object> data = new LinkedHashMap<>();
        var factory = new CompactDocumentFactory();
        data.put(1, factory.fromJsonObjectDeep(new JsonObject().put("org", "O").put("company", "A").put("generation", "G")
                .put("personId", "P1").put("startDay", 10).put("endDay", null)));
        data.put(2, factory.fromJsonObjectDeep(new JsonObject().put("org", "O").put("company", "A").put("generation", "G")
                .put("personId", "P1").put("startDay", 20).put("endDay", 30)));
        data.put(3, new JsonObject().put("org", "O").put("company", "B").put("generation", "G").put("personId", "P2"));
        data.put(4, new JsonObject().put("org", "O").put("company", "A").put("generation", "OLD").put("personId", "P3"));
        Expr scope = and(val("org").eq("O"), val("company").eq("A"), val("generation").eq("G"));
        Expr active = and(scope, val("startDay").lte(20), or(val("endDay").isNull(), val("endDay").gte(20)));
        assertEquals(2, count(data, active.end().count()));
        assertEquals(1, count(data, active.end().countDistinct("personId")));
        assertEquals(1, count(data, and(scope, val("startDay").eq(20)).end().count()));
    }

    @Test void distinctPreservesExactNumericIdsAndKeepsStringsAndBooleansSeparate() {
        assertEquals(6, count(rows(1, 1L, new BigDecimal("1.00"), "1", true, "P1", "p1", 2), CacheQuery.all().countDistinct("personId")));
        assertEquals(2, count(rows(9_007_199_254_740_992L, 9_007_199_254_740_993L), CacheQuery.all().countDistinct("personId")));
        fails(INVALID_REQUEST, () -> count(rows(List.of("P1")), CacheQuery.all().count("personId")));
        fails(INVALID_REQUEST, () -> count(rows(Double.NaN), CacheQuery.all().countDistinct("personId")));
    }

    @Test void dottedSingleFieldsWorkAndRowPaginationOrWildcardAggregatesAreRejected() {
        assertEquals(1, count(Map.of(1, new JsonObject().put("person", new JsonObject().put("id", "P1"))),
                CacheQuery.all().countDistinct("person.id")));
        for (CacheQuery invalid : List.of(CacheQuery.all().count().limit(1), CacheQuery.all().count().offset(0),
                CacheQuery.all().count().orderBy(Q.orderBy("personId")), CacheQuery.all().count().pruneMatches(true),
                CacheQuery.all().minBy("personId"), CacheQuery.all().aggregation(new Aggregation(AggregationOp.COUNT, PathRef.key())),
                CacheQuery.all().aggregation(new Aggregation(AggregationOp.COUNT_DISTINCT, PathRef.parseValue("people[].id"))),
                val("people[].id").eq("P1").end().count(),
                new CacheQuery().where(new LikeExpr(Operator.LIKE_REGEX, PathRef.parseValue("personId"), ".*", false)).count()))
            fails(INVALID_REQUEST, () -> count(rows("P1"), invalid));
        assertThrows(IllegalArgumentException.class, () -> CacheQuery.all().count("*"));
        assertThrows(IllegalArgumentException.class, () -> CacheQuery.all().countDistinct(""));
        assertThrows(IllegalArgumentException.class, () -> new CacheQueryEvaluator<>().evaluate(rows("P1"), CacheQuery.all().count()));
    }

    @Test void budgetsCountAllScannedRowsAndDistinctUtf8BytesWithoutReturningPartialCounts() {
        var data = rows("a", "a", "é");
        fails(SCAN_LIMIT, () -> evaluator.evaluate(data, key().eq("absent").end().count(), new AggregateLimits().setMaxScannedEntries(2)));
        assertEquals(2, evaluator.evaluate(data, CacheQuery.all().countDistinct("personId"),
                new AggregateLimits().setMaxDistinctEntries(2).setMaxDistinctBytes(3)));
        fails(DISTINCT_LIMIT, () -> evaluator.evaluate(data, CacheQuery.all().countDistinct("personId"), new AggregateLimits().setMaxDistinctEntries(1)));
        fails(DISTINCT_BYTES_LIMIT, () -> evaluator.evaluate(data, CacheQuery.all().countDistinct("personId"), new AggregateLimits().setMaxDistinctBytes(2)));
        assertEquals(3, evaluator.evaluate(data, CacheQuery.all().count("personId"), new AggregateLimits().setMaxDistinctEntries(1)));
    }

    @Test void cooperativeDeadlineIncludesQueueWaitAndChecksAfterTheLastRow() {
        AtomicLong time = new AtomicLong();
        ScalarAggregateEvaluator timed = new ScalarAggregateEvaluator(() -> time.addAndGet(1_000_000));
        fails(DEADLINE_EXCEEDED, () -> timed.evaluate(rows("P1"), CacheQuery.all().count(), new AggregateLimits().setMaxExecutionMillis(3), 0));
        fails(DEADLINE_EXCEEDED, () -> timed.evaluate(Map.of(), CacheQuery.all().count(), new AggregateLimits().setMaxExecutionMillis(1), 0));
        Thread.currentThread().interrupt();
        try { fails(INTERRUPTED, () -> count(rows("P1"), CacheQuery.all().count())); }
        finally { Thread.interrupted(); }
    }

    @Test void excessivelyDeepOrCyclicFiltersFailBeforeSerializationOrScanning() {
        Expr expr = val("personId").eq("P1");
        for (int i = 0; i < 20; i++) expr = not(expr);
        CacheQuery deep = expr.end().count();
        fails(INVALID_REQUEST, () -> count(rows("P1"), deep));
        List<Expr> children = new ArrayList<>();
        LogicExpr cyclic = new LogicExpr(Operator.LOGICAL_AND, children); children.add(cyclic);
        fails(INVALID_REQUEST, () -> count(rows("P1"), cyclic.end().count()));
    }
}
