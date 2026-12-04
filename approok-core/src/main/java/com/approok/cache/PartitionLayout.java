package com.approok.cache;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable placement plan for a snapshot of eligible stores. Stores are ranked independently
 * per partition using rendezvous hashing over their persistent identities. Installing a plan
 * and granting write authority are separate lifecycle operations.
 */
public final class PartitionLayout {
    /**
     * Identifies an eligible store by persistent identity and optional failure domain.
     * @param identity persistent cache replication identity
     * @param failureDomain optional host or zone label
     */
    public record Store(String identity, String failureDomain) {
        public Store {
            if (identity == null || identity.isBlank()) throw new IllegalArgumentException("Store identity is required");
            if (failureDomain != null && failureDomain.isBlank()) failureDomain = null;
        }
    }

    private record RankedStore(Store store, long score) {}

    private final int partitionCount;
    private final int copiesPerPartition;
    private final boolean useFailureDomains;
    private final PartitionKeyStrategy keyStrategy;
    private final List<Store> stores;

    private PartitionLayout(PartitioningConfig config, Collection<Store> candidates, PartitionKeyStrategy strategy) {
        if (!config.isEnabled()) throw new IllegalArgumentException("Partitioning must be enabled to plan a layout");
        partitionCount = config.getPartitionCount();
        copiesPerPartition = config.getCopiesPerPartition();
        useFailureDomains = config.getFailureDomainAttribute() != null;
        keyStrategy = Objects.requireNonNull(strategy, "keyStrategy");
        if (!config.getKeyStrategy().equals(strategy.id()))
            throw new IllegalArgumentException("Partition key strategy does not match the configuration");
        stores = List.copyOf(candidates);
        long minimum = config.getMinStoreNodes() == null ? (long) copiesPerPartition + 1 : config.getMinStoreNodes();
        if (minimum < copiesPerPartition)
            throw new IllegalArgumentException("minStoreNodes must be at least copiesPerPartition");
        if (stores.size() < minimum)
            throw new IllegalStateException("Partition layout requires at least " + minimum + " eligible stores");

        Set<String> identities = new HashSet<>();
        Set<String> domains = new HashSet<>();
        boolean requireDomains = useFailureDomains
                && config.getFailureDomainPolicy() == PartitioningConfig.FailureDomainPolicy.REQUIRE_DISTINCT;
        for (Store store : stores) {
            if (!identities.add(store.identity()))
                throw new IllegalArgumentException("Duplicate partition store identity: " + store.identity());
            if (store.failureDomain() != null) domains.add(store.failureDomain());
            else if (requireDomains) throw new IllegalStateException("Missing failure domain for store " + store.identity());
        }
        if (requireDomains && domains.size() < copiesPerPartition)
            throw new IllegalStateException("Partition layout requires at least " + copiesPerPartition + " distinct failure domains");
    }

    /**
     * Plans placement for the supplied store membership without changing any cache.
     * @param config partitioning settings
     * @param candidates snapshot of eligible stores
     * @param keyStrategy encoding matching the configured strategy identifier
     * @return placement plan
     */
    public static PartitionLayout plan(PartitioningConfig config, Collection<Store> candidates,
            PartitionKeyStrategy keyStrategy) {
        return new PartitionLayout(config, candidates, keyStrategy);
    }

    /** {@return the number of logical partitions} */
    public int partitionCount() { return partitionCount; }

    /**
     * Selects a logical partition using the configured key strategy.
     * @param key key to route
     * @return partition in the range from zero to the partition count exclusive
     */
    public int partitionOf(Object key) {
        return partitionOf(key, keyStrategy, partitionCount);
    }

    static int partitionOf(Object key, PartitionKeyStrategy strategy, int count) {
        byte[] encoded = Objects.requireNonNull(strategy.encode(Objects.requireNonNull(key, "key")), "encoded key");
        return Math.floorMod(ByteBuffer.wrap(sha256().digest(encoded)).getInt(), count);
    }

    /**
     * Looks up the planned store identities in primary-first order.
     * @param partition logical partition number
     * @return immutable list of store identities
     */
    public List<String> owners(int partition) {
        Objects.checkIndex(partition, partitionCount);
        var hash = sha256();
        byte[] partitionBytes = ByteBuffer.allocate(Integer.BYTES).putInt(partition).array();
        List<RankedStore> ranked = stores.stream().map(store -> {
            hash.update(partitionBytes);
            long score = ByteBuffer.wrap(hash.digest(store.identity().getBytes(StandardCharsets.UTF_8))).getLong();
            return new RankedStore(store, score);
        }).sorted((left, right) -> {
            int scoreOrder = Long.compareUnsigned(right.score(), left.score());
            return scoreOrder == 0 ? left.store().identity().compareTo(right.store().identity()) : scoreOrder;
        }).toList();

        if (!useFailureDomains)
            return ranked.stream().limit(copiesPerPartition).map(candidate -> candidate.store().identity()).toList();

        Set<String> domains = new HashSet<>();
        List<String> owners = new ArrayList<>(copiesPerPartition);
        for (RankedStore candidate : ranked) {
            Store store = candidate.store();
            if (store.failureDomain() != null && domains.add(store.failureDomain())) {
                owners.add(store.identity());
                if (owners.size() == copiesPerPartition) return List.copyOf(owners);
            }
        }
        for (RankedStore candidate : ranked) {
            String identity = candidate.store().identity();
            if (!owners.contains(identity)) owners.add(identity);
            if (owners.size() == copiesPerPartition) break;
        }
        return List.copyOf(owners);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 is required for partition placement", error);
        }
    }
}
