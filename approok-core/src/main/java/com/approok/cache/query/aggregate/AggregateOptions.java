package com.approok.cache.query.aggregate;

/**
 * Mutable routing and budget settings for a single count. The store applies its own
 * ceilings. Keep these settings stable while submitting the request.
 */
public final class AggregateOptions {

    /** Creates aggregate query options with their default values. */
    public AggregateOptions() {
    }
    private String targetNodeId;
    private AggregateLimits limits = new AggregateLimits();

    /**
     * {@return the explicit target, or null to use the primary for a clustered cache and the local store for a local cache}
     */
    public String getTargetNodeId() { return targetNodeId; }
    /**
     * Selects a known store or restores default selection with null.
     * @param value target node ID, possibly null
     * @return this options object
     * @throws IllegalArgumentException if the ID is blank
     */
    public AggregateOptions setTargetNodeId(String value) {
        if (value != null && value.isBlank()) throw new IllegalArgumentException("targetNodeId must not be blank");
        targetNodeId = value; return this;
    }
    /** {@return the currently configured limits by reference} */
    public AggregateLimits getLimits() { return limits; }
    /**
     * Stores the requested budget by reference.
     * @param value non-null limits
     * @return this options object
     * @throws NullPointerException if the limits are null
     */
    public AggregateOptions setLimits(AggregateLimits value) {
        limits = java.util.Objects.requireNonNull(value); return this;
    }
}
