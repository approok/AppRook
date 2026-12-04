package com.approok.cache.query.aggregate;

import com.approok.cache.query.model.AggregationOp;

/**
 * A count returned by the store that evaluated the request. The count describes that
 * store's evaluation of the submitted filter.
 * @param protocolVersion protocol version of the reply
 * @param op count operation that ran
 * @param value non-negative count
 * @param evaluatedNodeId store that evaluated the request
 */
public record ScalarAggregateResult(int protocolVersion, AggregationOp op, long value, String evaluatedNodeId) {
    /** {@return the same count as {@link #value()}} */
    public long getValue() { return value; }
}
