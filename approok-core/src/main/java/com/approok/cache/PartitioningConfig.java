package com.approok.cache;

import java.io.Serializable;
import java.util.Objects;

/**
 * Cache-level settings for planning a partitioned layout. Configure these before
 * planning. Changes to the key strategy or partition count require data migration.
 */
public final class PartitioningConfig implements Serializable {
    private static final long serialVersionUID = 1L;

    /** Controls whether placement must keep copies in distinct failure domains. */
    public enum FailureDomainPolicy {
        /** Require a separate failure domain for each copy. */
        REQUIRE_DISTINCT,
        /** Use distinct failure domains where available. */
        PREFER_DISTINCT
    }

    private boolean enabled;
    private int partitionCount = 256;
    private int copiesPerPartition = 2;
    private Integer minStoreNodes;
    private String keyStrategy = PartitionKeyStrategy.BUILT_IN_ID;
    private String layoutAuthorityIdentity;
    private String failureDomainAttribute;
    private FailureDomainPolicy failureDomainPolicy = FailureDomainPolicy.REQUIRE_DISTINCT;

    /** {@return whether true partitioning is requested} */
    public boolean isEnabled() { return enabled; }

    /**
     * Enables planning for a cache that requests true partitioning.
     * @param value whether true partitioning is requested
     * @return this configuration
     */
    public PartitioningConfig setEnabled(boolean value) { enabled = value; return this; }

    /** {@return the logical partition count} */
    public int getPartitionCount() { return partitionCount; }

    /**
     * Sets the number of logical partitions.
     * @param value positive logical partition count
     * @return this configuration
     */
    public PartitioningConfig setPartitionCount(int value) {
        requirePositive(value, "partitionCount");
        partitionCount = value;
        return this;
    }

    /** {@return the number of copies per partition, including the primary} */
    public int getCopiesPerPartition() { return copiesPerPartition; }

    /**
     * Sets the number of stores assigned to each partition.
     * @param value positive copy count including the primary
     * @return this configuration
     */
    public PartitioningConfig setCopiesPerPartition(int value) {
        requirePositive(value, "copiesPerPartition");
        copiesPerPartition = value;
        return this;
    }

    /** {@return the explicit minimum, or null to require one more store than the copy count} */
    public Integer getMinStoreNodes() { return minStoreNodes; }

    /**
     * Sets the membership minimum that the planner requires.
     * @param value positive minimum or null to derive the minimum from the copy count
     * @return this configuration
     */
    public PartitioningConfig setMinStoreNodes(Integer value) {
        if (value != null) requirePositive(value, "minStoreNodes");
        minStoreNodes = value;
        return this;
    }

    /** {@return the versioned identifier used to select the key strategy} */
    public String getKeyStrategy() { return keyStrategy; }

    /**
     * Selects the key encoding required by this configuration.
     * @param value nonblank strategy identifier
     * @return this configuration
     */
    public PartitioningConfig setKeyStrategy(String value) {
        keyStrategy = requireNonBlank(value, "keyStrategy");
        return this;
    }

    /** {@return the configured persistent replication identity that publishes the first placement, or null} */
    public String getLayoutAuthorityIdentity() { return layoutAuthorityIdentity; }

    /**
     * Selects the durable layout authority. Configure the same identity on every participating node.
     * @param value persistent replication identity, or null for planning only
     * @return this configuration
     */
    public PartitioningConfig setLayoutAuthorityIdentity(String value) {
        layoutAuthorityIdentity = value == null ? null : requireNonBlank(value, "layoutAuthorityIdentity");
        return this;
    }

    /** {@return the node attribute used for failure domains, or null to use distinct store identities} */
    public String getFailureDomainAttribute() { return failureDomainAttribute; }

    /**
     * Selects the attribute used to spread copies across hosts or zones.
     * @param value nonblank attribute name or null to disable failure-domain selection
     * @return this configuration
     */
    public PartitioningConfig setFailureDomainAttribute(String value) {
        failureDomainAttribute = value == null ? null : requireNonBlank(value, "failureDomainAttribute");
        return this;
    }

    /** {@return the policy applied when a failure-domain attribute is configured} */
    public FailureDomainPolicy getFailureDomainPolicy() { return failureDomainPolicy; }

    /**
     * Sets how the planner handles insufficient distinct failure domains.
     * @param value non-null failure-domain policy
     * @return this configuration
     */
    public PartitioningConfig setFailureDomainPolicy(FailureDomainPolicy value) {
        failureDomainPolicy = Objects.requireNonNull(value, "failureDomainPolicy");
        return this;
    }

    private static void requirePositive(int value, String name) {
        if (value <= 0) throw new IllegalArgumentException(name + " must be positive");
    }

    private static String requireNonBlank(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value;
    }
}
