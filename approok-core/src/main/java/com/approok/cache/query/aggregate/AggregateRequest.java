package com.approok.cache.query.aggregate;

import com.approok.cache.query.expr.CacheQuery;

/**
 * Versioned request sent to a single cache store. Use {@link AggregateProtocol} when
 * encoding or decoding it. The descriptor and limits are held by reference.
 * @param protocolVersion wire version used to interpret this request
 * @param cacheName cache to read
 * @param targetNodeId ID of the selected store
 * @param requirePrimary whether the selected store must still own the primary role
 * @param query validated count descriptor
 * @param limits requested work limits
 */
public record AggregateRequest(int protocolVersion, String cacheName, String targetNodeId,
        boolean requirePrimary, CacheQuery query, AggregateLimits limits) { }
