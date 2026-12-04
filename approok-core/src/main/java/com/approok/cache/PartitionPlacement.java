package com.approok.cache;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/**
 * Recorded placement of a map cache. Owners are ordered primary first for each
 * logical partition. A placement describes routing and does not grant write access.
 * @param cacheName cache to which the placement belongs
 * @param authorityIdentity persistent replication identity of its metadata authority
 * @param version positive placement version
 * @param keyStrategy versioned partition key strategy
 * @param partitions owners for every partition, indexed by logical partition number
 * @param primaryTerms write authority term for every partition
 */
public record PartitionPlacement(String cacheName, String authorityIdentity, long version, String keyStrategy,
                                 List<List<String>> partitions, List<Long> primaryTerms) {
    /** Constructs an initial placement whose partitions all start in term one. */
    public PartitionPlacement(String cacheName, String authorityIdentity, long version, String keyStrategy,
                              List<List<String>> partitions) {
        this(cacheName, authorityIdentity, version, keyStrategy, partitions, null);
    }

    public PartitionPlacement {
        requireText(cacheName, "cacheName");
        requireText(authorityIdentity, "authorityIdentity");
        requireText(keyStrategy, "keyStrategy");
        if (version <= 0) throw new IllegalArgumentException("Placement version must be positive");
        partitions = partitions.stream().map(List::copyOf).toList();
        if (partitions.isEmpty() || partitions.getFirst().isEmpty())
            throw new IllegalArgumentException("Placement must have partitions and owners");
        if (primaryTerms == null && version != 1)
            throw new IllegalArgumentException("Primary terms are required after the initial placement");
        primaryTerms = primaryTerms == null ? Collections.nCopies(partitions.size(), 1L) : List.copyOf(primaryTerms);
        if (primaryTerms.size() != partitions.size() || primaryTerms.stream().anyMatch(term -> term <= 0 || term > version))
            throw new IllegalArgumentException("Invalid partition primary terms");
        int copies = partitions.getFirst().size();
        for (List<String> owners : partitions) {
            if (owners.size() != copies || new HashSet<>(owners).size() != copies)
                throw new IllegalArgumentException("Every partition needs the same number of distinct owners");
            owners.forEach(owner -> requireText(owner, "store identity"));
        }
    }

    PartitionPlacement withPrimary(int partition, String target) {
        var owners = new ArrayList<>(partitions.get(partition));
        if (!owners.remove(target) || target.equals(partitions.get(partition).getFirst()))
            throw new IllegalArgumentException("The target must be an assigned replica");
        owners.addFirst(target);
        var updated = new ArrayList<>(partitions);
        updated.set(partition, owners);
        var terms = new ArrayList<>(primaryTerms);
        terms.set(partition, Math.incrementExact(terms.get(partition)));
        return new PartitionPlacement(cacheName, authorityIdentity, Math.incrementExact(version), keyStrategy, updated, terms);
    }

    static String requireText(String value, String field) {
        Objects.requireNonNull(value, field);
        if (value.isBlank()) throw new IllegalArgumentException(field + " must not be blank");
        return value;
    }
}
