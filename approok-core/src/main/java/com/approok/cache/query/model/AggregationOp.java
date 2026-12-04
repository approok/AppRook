package com.approok.cache.query.model;

/** Specifies whether a query selects a matching row or counts entries or field values. */
public enum AggregationOp {
    /** Selects a row with the smallest resolved comparison value. */
    MIN_BY,
    /** Selects a row with the largest resolved comparison value. */
    MAX_BY,
    /** Counts all matching entries. */
    COUNT,
    /** Counts matching entries with a non-null scalar at the selected path. */
    COUNT_FIELD,
    /** Counts distinct non-null scalars at the selected path. */
    COUNT_DISTINCT;

    /** {@return true for the three count operations executed by the scalar aggregate API} */
    public boolean isScalar() {
        return this == COUNT || this == COUNT_FIELD || this == COUNT_DISTINCT;
    }
}
