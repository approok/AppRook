package com.approok.cache.query.eval;

import com.approok.cache.query.aggregate.AggregateException;
import com.approok.cache.query.aggregate.AggregateLimits;
import com.approok.cache.query.expr.*;
import com.approok.cache.query.model.*;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import static com.approok.cache.query.aggregate.AggregateException.Code.*;

/**
 * Performs a bounded synchronous scan for scalar count queries. Missing fields are
 * skipped by field counts. Distinct counting keeps strings, booleans and normalized
 * numbers as separate identity types.
 */
public final class ScalarAggregateEvaluator {
    private final LongSupplier clock;
    /** Creates a scalar aggregate evaluator with default field values. */
    public ScalarAggregateEvaluator() { this(System::nanoTime); }
    ScalarAggregateEvaluator(LongSupplier clock) { this.clock = clock; }

    /**
     * Starts the evaluation budget at call time.
     * @param store entries to scan
     * @param query scalar count descriptor
     * @param limits scan, time and distinct limits
     * @return successful count
     * @throws AggregateException if the query is invalid, interrupted or exceeds a limit
     */
    public long evaluate(Map<Object, ?> store, CacheQuery query, AggregateLimits limits) {
        return evaluate(store, query, limits, clock.getAsLong());
    }

    /**
     * Starts the evaluation budget at the supplied monotonic time. Supply the enqueue time
     * when time waiting for a worker should count against the budget.
     * @param store entries to scan
     * @param query scalar count descriptor
     * @param limits scan, time and distinct limits
     * @param startedNanos start reading from {@link System#nanoTime()}
     * @return successful count
     * @throws AggregateException if the query is invalid, interrupted or exceeds a limit
     */
    public long evaluate(Map<Object, ?> store, CacheQuery query, AggregateLimits limits, long startedNanos) {
        validate(query);
        AggregateLimits budget = limits.boundedBy(limits); // validate and snapshot mutable configuration
        Runnable check = () -> {
            if (Thread.currentThread().isInterrupted()) throw new AggregateException(INTERRUPTED);
            if (clock.getAsLong() - startedNanos >= TimeUnit.MILLISECONDS.toNanos(budget.getMaxExecutionMillis()))
                throw new AggregateException(DEADLINE_EXCEEDED);
        };
        check.run();
        Aggregation aggregation = query.getAggregation();
        Set<Object> distinct = aggregation.getOp() == AggregationOp.COUNT_DISTINCT ? new HashSet<>() : null;
        long scanned = 0, count = 0, bytes = 0;
        ExprMatcher matcher = new ExprMatcher();
        for (Map.Entry<Object, ?> row : store.entrySet()) {
            check.run();
            if (++scanned > budget.getMaxScannedEntries()) throw new AggregateException(SCAN_LIMIT);
            if (!matcher.matches(row.getKey(), row.getValue(), query.getWhere())) continue;
            if (aggregation.getOp() == AggregationOp.COUNT) { count++; continue; }
            Object value = PathResolver.resolve(row.getKey(), row.getValue(), aggregation.getPath());
            if (value == null) continue;
            if (!(value instanceof String || value instanceof Boolean || value instanceof Number))
                throw new AggregateException(INVALID_REQUEST);
            if (distinct == null) { count++; continue; }
            Object identity = canonical(value);
            String encoded = identity instanceof String text ? text : identity.toString();
            long size = utf8Bytes(encoded, budget.getMaxDistinctBytes(), check);
            if (distinct.contains(identity)) continue;
            if (distinct.size() >= budget.getMaxDistinctEntries()) throw new AggregateException(DISTINCT_LIMIT);
            if (size > budget.getMaxDistinctBytes() - bytes) throw new AggregateException(DISTINCT_BYTES_LIMIT);
            distinct.add(identity); bytes += size; count++;
        }
        check.run();
        return count;
    }

    private static Object canonical(Object value) {
        if (value instanceof String || value instanceof Boolean) return value;
        BigDecimal number;
        if (value instanceof BigDecimal decimal) number = decimal;
        else if (value instanceof BigInteger integer) {
            if (integer.bitLength() > 16_384) throw new AggregateException(INVALID_REQUEST);
            number = new BigDecimal(integer);
        } else if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long)
            number = BigDecimal.valueOf(((Number) value).longValue());
        else if (value instanceof Double d && Double.isFinite(d)) number = BigDecimal.valueOf(d);
        else if (value instanceof Float f && Float.isFinite(f)) number = new BigDecimal(Float.toString(f));
        else throw new AggregateException(INVALID_REQUEST);
        if (number.precision() > 4_096 || Math.abs((long) number.scale()) > 100_000)
            throw new AggregateException(INVALID_REQUEST);
        return number.stripTrailingZeros(); // Exact across numeric types; never coerce string IDs to numbers.
    }

    private static long utf8Bytes(String text, long ceiling, Runnable check) {
        if (text.length() > ceiling) throw new AggregateException(DISTINCT_BYTES_LIMIT);
        long size = 0;
        for (int i = 0; i < text.length(); i++) {
            if ((i & 1023) == 0) check.run();
            char c = text.charAt(i);
            if (c < 0x80) size++;
            else if (c < 0x800) size += 2;
            else if (Character.isHighSurrogate(c) && i + 1 < text.length() && Character.isLowSurrogate(text.charAt(i + 1))) {
                size += 4; i++;
            } else size += Character.isSurrogate(c) ? 1 : 3;
            if (size > ceiling) throw new AggregateException(DISTINCT_BYTES_LIMIT);
        }
        return size;
    }

    /**
     * Checks the allowed operations, path shape, and structure of a scalar query.
     * @param query count descriptor to check
     * @throws AggregateException if the descriptor cannot be evaluated as a count
     */
    public static void validate(CacheQuery query) {
        if (query == null || query.getAggregation() == null || query.getAggregation().getOp() == null
                || !query.getAggregation().getOp().isScalar() || query.getLimit() != null || query.getOffset() != null
                || (query.getOrderBy() != null && !query.getOrderBy().isEmpty())
                || Boolean.TRUE.equals(query.getPruneMatches())
                || (query.getPruneTargets() != null && !query.getPruneTargets().isEmpty()) || query.getResultType() != null)
            throw new AggregateException(INVALID_REQUEST);
        Aggregation aggregate = query.getAggregation();
        if (aggregate.getOp() == AggregationOp.COUNT) {
            if (aggregate.getPath() != null) throw new AggregateException(INVALID_REQUEST);
        } else {
            path(aggregate.getPath());
            if (aggregate.getPath().getRoot() != RootTarget.VALUE || aggregate.getPath().getSegments().isEmpty())
                throw new AggregateException(INVALID_REQUEST);
        }
        if (query.getWhere() != null) expression(query.getWhere(), 1, new int[1]);
    }

    private static void path(PathRef path) {
        if (path == null || path.getRoot() == null || path.getSegments() == null || path.getSegments().size() > 16)
            throw new AggregateException(INVALID_REQUEST);
        for (String part : path.getSegments())
            if (part == null || part.isBlank() || part.length() > 128 || part.contains("[") || part.contains("]") || part.contains("*"))
                throw new AggregateException(INVALID_REQUEST);
    }

    private static void expression(Expr expr, int depth, int[] nodes) {
        if (expr == null || depth > 16 || ++nodes[0] > 256) throw new AggregateException(INVALID_REQUEST);
        if (expr instanceof LogicExpr logic) {
            if ((logic.getOp() != Operator.LOGICAL_AND && logic.getOp() != Operator.LOGICAL_OR)
                    || logic.getChildren() == null || logic.getChildren().isEmpty() || logic.getChildren().size() > 256)
                throw new AggregateException(INVALID_REQUEST);
            for (Expr child : logic.getChildren()) expression(child, depth + 1, nodes);
        } else if (expr instanceof NotExpr not) expression(not.getChild(), depth + 1, nodes);
        else if (expr instanceof CompareExpr compare) {
            if (compare.getOp() == null || !Set.of(Operator.CMP_EQ, Operator.CMP_NE, Operator.CMP_GT,
                    Operator.CMP_GTE, Operator.CMP_LT, Operator.CMP_LTE).contains(compare.getOp()))
                throw new AggregateException(INVALID_REQUEST);
            path(compare.getLeft()); literal(compare.getRight());
        } else if (expr instanceof InExpr in) {
            path(in.getLeft());
            if (in.getCandidates() == null || in.getCandidates().size() > 256) throw new AggregateException(INVALID_REQUEST);
            in.getCandidates().forEach(ScalarAggregateEvaluator::literal);
        } else if (expr instanceof ExistsExpr exists) path(exists.getPath());
        else if (expr instanceof IsNullExpr nil) path(nil.getPath());
        else if (expr instanceof LikeExpr like) {
            path(like.getLeft());
            // Java regex cannot be bounded by cooperative row-level deadlines.
            if (like.getOp() == null || !Set.of(Operator.LIKE_CONTAINS, Operator.LIKE_STARTS_WITH,
                    Operator.LIKE_ENDS_WITH).contains(like.getOp()) || like.getPattern() == null || like.getPattern().length() > 4096)
                throw new AggregateException(INVALID_REQUEST);
        } else throw new AggregateException(INVALID_REQUEST);
    }

    private static void literal(Literal literal) {
        if (literal == null || literal.getType() == null) throw new AggregateException(INVALID_REQUEST);
        boolean valid = switch (literal.getType()) {
            case NULL -> true;
            case STRING -> literal.getString() != null && literal.getString().length() <= 4096;
            case NUMBER -> literal.getNumber() != null && Double.isFinite(literal.getNumber());
            case BOOLEAN -> literal.getBool() != null;
        };
        if (!valid) throw new AggregateException(INVALID_REQUEST);
    }
}
