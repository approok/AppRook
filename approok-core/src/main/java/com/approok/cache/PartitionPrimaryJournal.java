package com.approok.cache;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Serializes a partition's writes, applied replication and primary fence on the same local WAL. */
final class PartitionPrimaryJournal implements AutoCloseable {
    record Scope(String cacheName, String layoutAuthority, int partition) implements Serializable {}

    record State(Scope scope, List<String> stores, long term, String primary, long sequence,
                 String frozenFor, int partitionCount, String keyStrategy) implements Serializable {
        State {
            stores = List.copyOf(stores);
        }

        State withSequence(long nextSequence) {
            return new State(scope, stores, term, primary, nextSequence, frozenFor, partitionCount, keyStrategy);
        }

        State freeze(String target) {
            return new State(scope, stores, term, primary, sequence, target, partitionCount, keyStrategy);
        }

        State activate(String target) {
            return new State(scope, stores, Math.incrementExact(term), target, sequence, null, partitionCount, keyStrategy);
        }
    }

    /** Issued only after the current primary durably freezes and its pending outbox drains. */
    static final class Frozen {
        private final State state;
        private Frozen(State state) { this.state = state; }
        long sequence() { return state.sequence(); }
    }

    private final CacheDurableStore journal;
    private final String localIdentity;
    private boolean closed;

    PartitionPrimaryJournal(CacheDurableStore journal, String localIdentity, PartitionPlacement layout, int partition) {
        this(journal, localIdentity, new Scope(layout.cacheName(), layout.authorityIdentity(), partition),
                layout.partitions().get(partition), layout.primaryTerms().get(partition), layout.partitions().size(), layout.keyStrategy());
    }

    /** Recovers a provisioned shard in response to its pinned authority's control command. */
    PartitionPrimaryJournal(CacheDurableStore journal, String localIdentity, Scope scope) {
        this(journal, localIdentity, scope, null, 0, 0, null);
    }

    private PartitionPrimaryJournal(CacheDurableStore journal, String localIdentity, Scope scope, List<String> stores,
                                    long layoutTerm, int partitionCount, String keyStrategy) {
        this.journal = journal;
        this.localIdentity = localIdentity;
        try {
            State recovered = journal.partitionPrimary();
            if (recovered == null) {
                if (layoutTerm != 1 || !stores.contains(localIdentity))
                    throw new IllegalStateException("The partition journal has not been provisioned");
                journal.commitPartition(null, List.of(), new State(scope, stores, 1, stores.getFirst(), 0, null,
                        partitionCount, keyStrategy));
            } else {
                if (!scope.equals(recovered.scope()) || !recovered.stores().contains(localIdentity)
                        || (stores != null && (!Set.copyOf(stores).equals(Set.copyOf(recovered.stores()))
                        || (layoutTerm == recovered.term() && !stores.getFirst().equals(recovered.primary())))))
                    throw new IllegalStateException("The partition journal has a different placement");
                journal.confirmDurability();
                if (stores != null) prepareRouting(partitionCount, keyStrategy);
            }
        } catch (RuntimeException error) {
            try { journal.close(); } catch (Exception closeError) { error.addSuppressed(closeError); }
            throw error;
        }
    }

    synchronized void prepareRouting(int count, String strategy) {
        State current = state();
        if (current.partitionCount() == 0 && current.keyStrategy() == null) {
            journal.commitPartition(null, List.of(), new State(current.scope(), current.stores(), current.term(),
                    current.primary(), current.sequence(), current.frozenFor(), count, strategy));
        } else if (current.partitionCount() != count || !Objects.equals(current.keyStrategy(), strategy)) {
            throw new IllegalStateException("Partition key routing differs from the journal");
        }
    }

    synchronized void validateKey(Object key) {
        State current = state();
        if (current.partitionCount() <= 0 || !PartitionKeyStrategy.BUILT_IN_ID.equals(current.keyStrategy()))
            throw new IllegalStateException("Prepare this partition store with the built-in key strategy");
        if (PartitionLayout.partitionOf(key, PartitionKeyStrategy.builtIn(), current.partitionCount()) != current.scope().partition())
            throw new IllegalArgumentException("Cache key belongs to a different partition");
    }

    synchronized List<String> replicasForWrite(long term) {
        requirePrimary(term, false);
        return state().stores().stream().filter(owner -> !localIdentity.equals(owner)).toList();
    }

    synchronized Object readPrimary(long term, Object key) {
        requirePrimary(term, false);
        return get(key);
    }

    synchronized void requirePrimary(long term, boolean allowFrozen) {
        State current = state();
        if (current.term() != term || !localIdentity.equals(current.primary())
                || (!allowFrozen && current.frozenFor() != null))
            throw new IllegalStateException("This store cannot serve the requested partition primary term");
    }

    synchronized long commitPrimary(long term, CacheDurableStore.Mutation mutation, List<CacheRemoteQueueEntry> deliveries) {
        requirePrimary(term, false);
        State current = state();
        long sequence = Math.incrementExact(current.sequence());
        var targets = new HashSet<>(current.stores());
        targets.remove(localIdentity);
        CacheDurableStore.State durable = journal.state();
        long index = durable.sequence;
        var pending = new ArrayList<CacheDurableStore.Pending>();
        for (CacheRemoteQueueEntry entry : deliveries) {
            var delivery = entry.pending();
            if (!targets.remove(delivery.identity()))
                throw new IllegalArgumentException("Duplicate or unassigned partition replica delivery");
            index = Math.incrementExact(index);
            pending.add(new CacheDurableStore.Pending(index, delivery.nodeId(), delivery.identity(),
                    delivery.message(), 0, false, durable.stream, sequence, term));
        }
        if (!targets.isEmpty()) throw new IllegalArgumentException("Missing partition replica delivery");
        journal.commitPartition(Objects.requireNonNull(mutation), pending, current.withSequence(sequence));
        return sequence;
    }

    /** Apply an operation already authenticated as coming from the current partition primary. */
    synchronized void applyReplica(String source, long term, long sequence, CacheDurableStore.Mutation mutation) {
        State current = state();
        if (current.term() != term || !current.primary().equals(source) || localIdentity.equals(source)
                || sequence <= 0)
            throw new IllegalStateException("Replication is not from this partition's current primary term");
        if (sequence <= current.sequence()) return;
        if (sequence != Math.incrementExact(current.sequence()))
            throw new IllegalStateException("Missing predecessor in the partition WAL");
        journal.commitPartition(Objects.requireNonNull(mutation), List.of(), current.withSequence(sequence));
    }

    /** Keep the fence across retries, even when replication work must still be drained. */
    synchronized Frozen freeze(long term, String target) {
        State current = state();
        if (current.term() != term || !localIdentity.equals(current.primary())
                || localIdentity.equals(target) || !current.stores().contains(target))
            throw new IllegalStateException("Only the current primary can freeze for an assigned replica");
        Math.incrementExact(term);
        if (current.frozenFor() == null) {
            current = current.freeze(target);
            journal.commitPartition(null, List.of(), current);
        } else if (!current.frozenFor().equals(target)) {
            throw new IllegalStateException("The partition is already frozen for another replica");
        }
        if (!journal.state().pending.isEmpty())
            throw new IllegalStateException("Partition replication is still pending");
        journal.confirmDurability();
        return new Frozen(current);
    }

    /** Install a verified fence for this partition after replay through its exact final sequence. */
    synchronized void activate(Frozen fence) {
        State current = state();
        State source = fence.state;
        if (!current.scope().equals(source.scope()) || !current.stores().equals(source.stores()))
            throw new IllegalStateException("Fence does not belong to this partition");
        install(source.primary(), source.term(), source.frozenFor(), source.sequence());
    }

    synchronized void prepare(String source, long term, String target, long sequence) {
        requireReady(state(), source, term, target, sequence);
        journal.confirmDurability();
    }

    /** Called after the authenticated layout authority commits the successor placement. */
    synchronized void install(String source, long term, String target, long sequence) {
        State current = state();
        if (current.term() == Math.incrementExact(term) && current.primary().equals(target)
                && current.sequence() >= sequence) {
            journal.confirmDurability();
            return;
        }
        requireReady(current, source, term, target, sequence);
        journal.commitPartition(null, List.of(), current.activate(target));
    }

    private void requireReady(State current, String source, long term, String target, long sequence) {
        if (current.term() != term || !current.primary().equals(source)
                || source.equals(target) || !current.stores().contains(target) || current.sequence() != sequence
                || (localIdentity.equals(source) && (!target.equals(current.frozenFor()) || !journal.state().pending.isEmpty())))
            throw new IllegalStateException("Partition journal is not ready for the fenced primary transition");
    }

    synchronized CacheRemoteQueueEntry nextPendingDelivery() {
        state();
        CacheDurableStore.State durable = journal.state();
        var first = durable.pending.firstEntry();
        return first == null ? null : new CacheRemoteQueueEntry(first.getValue(), durable.stream);
    }

    synchronized List<CacheRemoteQueueEntry> pendingDeliveries() {
        state();
        CacheDurableStore.State durable = journal.state();
        return durable.pending.values().stream().map(pending -> new CacheRemoteQueueEntry(pending, durable.stream)).toList();
    }

    synchronized void acknowledge(long delivery) {
        state();
        if (journal.state().pending.containsKey(delivery)) journal.acknowledge(delivery);
    }

    synchronized Object get(Object key) {
        state();
        return journal.state().data.get(key);
    }

    private State state() {
        if (closed) throw new IllegalStateException("Partition journal is closed");
        return journal.partitionPrimary();
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        journal.close();
    }
}
