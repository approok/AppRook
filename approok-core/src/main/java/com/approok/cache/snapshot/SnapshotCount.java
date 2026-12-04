package com.approok.cache.snapshot;

import com.approok.cache.query.model.AggregationOp;

/**
 * Result of scanning one ready view at the target.
 * @param protocolVersion snapshot protocol version
 * @param snapshot identity of the view that was scanned
 * @param op count operation that produced the value
 * @param value non-negative count
 */
public record SnapshotCount(int protocolVersion, ReadySnapshot snapshot, AggregationOp op, long value) { }
