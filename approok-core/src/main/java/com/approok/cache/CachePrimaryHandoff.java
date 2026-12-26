package com.approok.cache;

import com.approok.core.cluster.ClusterNode;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.type.TcpMessageCode;
import org.apache.commons.lang3.SerializationException;
import org.apache.commons.lang3.SerializationUtils;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.ObjectInputFilter;
import java.io.ObjectInputStream;
import java.io.Serializable;
import java.util.*;

/**
 * Durable ownership fence and pull/commit handoff. All state changes serialize with cache writes.
 * Import commits the original operation IDs, dependency history and retirement obligations in one WAL
 * transaction. The source deletes only after that import; lost replies repeat the same transfer ID.
 * Descendant owners inherit unfinished predecessors, and target queues sort by original owner term.
 * A new owner admits writes after predecessor imports and its own local replay complete. A predecessor
 * whose sole disk is unreachable cannot be skipped safely: recovery waits for its topology event.
 */
final class CachePrimaryHandoff implements AutoCloseable {
    /**
     * Identifies the term and node identity that own a set of pending operations.
     *
     * @param term term for this operation
     * @param identity identity for this operation
     */
    record Source(long term, String identity) implements Serializable {}
    /**
     * Publishes leadership and the outstanding handoff dependencies of a cache.
     *
     * @param term term for this operation
     * @param identity identity for this operation
     * @param nodeId node identifier
     * @param lineage lineage for this operation
     * @param awaiting awaiting for this operation
     * @param covered covered for this operation
     */
    record Announcement(long term, String identity, String nodeId, Map<Long, String> lineage,
                        Set<Source> awaiting, Map<Source, String> covered) implements Serializable {}
    /**
     * Requests outstanding replication work from a previous primary.
     *
     * @param source source for this operation
     * @param commit commit for this operation
     * @param authority authority for this operation
     */
    record Request(Source source, String commit, Announcement authority) implements Serializable {}
    /**
     * Transfers pending operations together with information about their ownership.
     *
     * @param source source for this operation
     * @param transferId transfer ID for this operation
     * @param pending pending for this operation
     * @param dependencies dependencies for this operation
     * @param covered covered for this operation
     * @param cleanup cleanup for this operation
     */
    record Batch(Source source, String transferId, List<CacheDurableStore.Pending> pending,
                 Set<Source> dependencies, Map<Source, String> covered, Map<Source, String> cleanup) implements Serializable {}

    /** Durable bookkeeping for primary ownership, handoff progress, and cleanup. */
    static final class State implements Serializable {
        private static final long serialVersionUID = 1L;
        long term;
        String identity;
        String nodeId;
        final Map<Long, String> lineage = new TreeMap<>();
        final Set<Source> awaiting = new LinkedHashSet<>();
        final Map<Source, String> covered = new LinkedHashMap<>();
        final Map<Source, String> cleanup = new LinkedHashMap<>();
        final Map<Source, String> exports = new LinkedHashMap<>();
        Source activeExport;
        boolean exportRetired;
        boolean ready;
        State() {}
        State(State other) {
            term = other.term; identity = other.identity; nodeId = other.nodeId; ready = other.ready;
            lineage.putAll(other.lineage); awaiting.addAll(other.awaiting); covered.putAll(other.covered);
            cleanup.putAll(other.cleanup); exports.putAll(other.exports);
            activeExport = other.activeExport; exportRetired = other.exportRetired;
        }
    }

    private final CacheWrapper<?> cache;
    private final Caching caching;
    volatile State state;
    private final Set<String> watched = new HashSet<>();
    private Call active;
    private long retryTimer = -1;
    private int failures;
    private boolean closed;
    private boolean started;
    /** Tracks an in-flight handoff call and its source. */
    private final class Call {
        final Source source;
        final String commit;
        final ClusterNode node;
        final Object socket;
        final long term = state.term;
        final String id = UUID.randomUUID().toString();
        final Runnable release;
        long timeout = -1;
        Call(Source source, String commit, ClusterNode node, Runnable release) {
            this.source = source; this.commit = commit; this.node = node; socket = node.getComSocket(); this.release = release;
        }
    }

    CachePrimaryHandoff(CacheWrapper<?> cache) {
        this.cache = cache; caching = cache.getContext().caching();
        State recovered = cache.durableStore.state().leadership;
        state = recovered == null ? new State() : new State(recovered);
        if (recovered == null) {
            state.nodeId = cache.getPrimaryNodeId();
            ClusterNode member = cache.getCluster().getNodes().get(state.nodeId);
            state.identity = member == null ? null : member.getCacheReplicationIdentity();
            // Pre-handoff WALs contain locally owned pending operations but no leadership record.
            // Seed their original owner before accepting a newer remote cache definition.
            if (!cache.durableStore.state().pending.isEmpty()) {
                state.identity = localIdentity(); state.nodeId = cache.getContext().id();
            }
            if (state.identity != null) state.lineage.put(0L, state.identity);
            state.ready = true;
        }
        if (Objects.equals(state.identity, localIdentity())) state.nodeId = cache.getContext().id();
        cache.installPrimaryNodeId(state.nodeId);
        cache.durableStore.leadership(state);
    }

    private String localIdentity() { return cache.getContext().getCacheReplicationIdentity(); }
    boolean localOwner() { return Objects.equals(state.identity, localIdentity()); }
    boolean canDispatch() { return started && localOwner() && state.awaiting.isEmpty(); }
    void requireWritable() {
        if (!localOwner() || !state.ready) throw new IllegalStateException("Cache primary is recovering its durable outbox: " + cache.getName());
    }
    Announcement announcement() {
        State current = state;
        return new Announcement(current.term, current.identity, current.nodeId, new TreeMap<>(current.lineage),
                new LinkedHashSet<>(current.awaiting), new LinkedHashMap<>(current.covered));
    }
    String metadata() { return Base64.getEncoder().encodeToString(SerializationUtils.serialize(announcement())); }
    // Leadership metadata is a separate stream and contains no application values.
    private static final ObjectInputFilter LEADERSHIP = ObjectInputFilter.Config.createFilter(
            "maxdepth=64;maxrefs=250000;maxarray=250000;" + Announcement.class.getName() + ";" + Source.class.getName()
            + ";java.lang.String;java.lang.Long;java.lang.Number;java.util.TreeMap;java.util.LinkedHashMap;"
            + "java.util.HashMap;java.util.LinkedHashSet;java.util.HashSet;java.util.Map$Entry;!*");

    static Announcement decode(String value) {
        try (var input = new ObjectInputStream(new ByteArrayInputStream(Base64.getDecoder().decode(value)))) {
            var current = input.getObjectInputFilter();
            input.setObjectInputFilter(current == null ? LEADERSHIP : ObjectInputFilter.merge(current, LEADERSHIP));
            return (Announcement) input.readObject();
        } catch (IOException | ClassNotFoundException failure) {
            throw new SerializationException(failure);
        }
    }
    static String fenceToken(Announcement authority) { return "FENCED:" + authority.term() + ":" + authority.identity(); }

    void start() { synchronized (cache) { started = true; watch(); progress(); } }
    void changeTo(String nodeId) {
        synchronized (cache) {
            ClusterNode previousOwner = cache.getCluster().getNodes().get(state.nodeId);
            observeOwner(previousOwner);
            ClusterNode member = cache.getCluster().getNodes().get(nodeId);
            String identity = member == null ? null : member.getCacheReplicationIdentity();
            if (Objects.equals(nodeId, state.nodeId) && (identity == null || Objects.equals(identity, state.identity))) return;
            if (identity == null) {
                if (state.identity != null) throw new IllegalStateException("New cache primary has no persistent identity");
                State next = new State(state); next.nodeId = nodeId; commit(next); return; // initial definition before discovery
            }
            if (state.identity == null || identity.equals(state.identity)) {
                State next = new State(state); next.nodeId = nodeId; next.identity = identity;
                next.lineage.put(next.term, identity); next.ready = next.awaiting.isEmpty(); commit(next); return;
            }
            Map<Long, String> lineage = new TreeMap<>(state.lineage); lineage.put(state.term + 1, identity);
            accept(new Announcement(state.term + 1, identity, nodeId, lineage, Set.of(), Map.of()));
        }
    }
    void observeOwner(ClusterNode owner) {
        synchronized (cache) {
            if (state.identity == null && owner != null && Objects.equals(owner.id(), state.nodeId)
                    && owner.getCacheReplicationIdentity() != null) {
                State next = new State(state); next.identity = owner.getCacheReplicationIdentity();
                next.lineage.put(next.term, next.identity); commit(next);
            }
        }
    }

    void accept(Announcement announced) {
        synchronized (cache) {
            Objects.requireNonNull(announced.identity()); Objects.requireNonNull(announced.nodeId());
            int limit = cache.getConfig().getReplication().getMaxReceiptStreams();
            if (announced.term() < 0 || announced.term() >= limit || announced.lineage().size() != announced.term() + 1)
                throw new IllegalStateException("Incomplete or oversized cache primary history");
            for (long term = 0; term <= announced.term(); term++)
                if (announced.lineage().get(term) == null) throw new IllegalStateException("Missing cache primary predecessor");
            Set<Source> mentioned = new HashSet<>(announced.awaiting()); mentioned.addAll(announced.covered().keySet());
            for (Source source : mentioned) if (source.term() >= announced.term() || source.term() < 0
                    || !Objects.equals(announced.lineage().get(source.term()), source.identity()))
                throw new IllegalStateException("Handoff source does not belong to the cache primary history");
            if (announced.term() < state.term) throw new IllegalStateException("Obsolete cache primary term");
            if (announced.term() == state.term && state.identity != null && !state.identity.equals(announced.identity()))
                throw new IllegalStateException("Conflicting cache primary at the same term");
            if (state.identity != null && !Objects.equals(announced.lineage().get(state.term), state.identity))
                throw new IllegalStateException("Cache primary lineage does not extend the current owner");
            if (!Objects.equals(announced.lineage().get(announced.term()), announced.identity()))
                throw new IllegalStateException("Invalid cache primary lineage");
            State next = new State(state);
            for (var owner : announced.lineage().entrySet()) {
                if (owner.getKey() > announced.term() || owner.getKey() < 0) throw new IllegalStateException("Invalid primary term");
                String previous = next.lineage.putIfAbsent(owner.getKey(), owner.getValue());
                if (previous != null && !previous.equals(owner.getValue())) throw new IllegalStateException("Conflicting cache primary history");
            }
            boolean transition = announced.term() != state.term;
            if (transition && localOwner()) {
                Source outgoing = new Source(state.term, state.identity);
                next.exports.putIfAbsent(outgoing, UUID.randomUUID().toString());
                next.activeExport = outgoing; next.exportRetired = false;
            }
            next.term = announced.term(); next.identity = announced.identity(); next.nodeId = announced.nodeId();
            next.awaiting.addAll(announced.awaiting());
            for (var prior : next.lineage.entrySet()) if (prior.getKey() < next.term)
                next.awaiting.add(new Source(prior.getKey(), prior.getValue()));
            merge(next.covered, announced.covered()); next.awaiting.removeAll(next.covered.keySet());
            if (transition) next.ready = false;
            commit(next);
            if (transition) cancelActive();
            caching.replicationQueue().ownershipChanged(cache);
            progress();
        }
    }

    void validateReplication(CacheMessage<?> message) {
        synchronized (cache) {
            if (state.identity == null && state.term == 0 && Objects.equals(state.nodeId, message.getNodeId())
                    && message.getPrimaryIdentity() != null) {
                State next = new State(state); next.identity = message.getPrimaryIdentity(); next.lineage.put(0L, next.identity); commit(next);
            }
            if (message.getPrimaryTerm() != state.term || !Objects.equals(message.getPrimaryIdentity(), state.identity))
                throw new IllegalStateException("Replication belongs to an obsolete primary term");
        }
    }

    private void check(State next) {
        int limit = cache.getConfig().getReplication().getMaxReceiptStreams();
        if (next.lineage.size() > limit || next.covered.size() > limit || next.exports.size() > limit
                || next.awaiting.size() > limit || next.cleanup.size() > limit)
            throw new IllegalStateException("Cache handoff history capacity exceeded");
    }
    private static void merge(Map<Source, String> into, Map<Source, String> values) {
        values.forEach((source, id) -> {
            String previous = into.putIfAbsent(source, id);
            if (previous != null && !previous.equals(id)) throw new IllegalStateException("Conflicting cache handoff receipt");
        });
    }
    private void commit(State next) {
        check(next); cache.durableStore.leadership(next); install(next);
    }
    void install(State next) {
        state = next; cache.installPrimaryNodeId(next.nodeId); watch();
    }
    private void watch() {
        Set<String> identities = new HashSet<>();
        if (state.identity != null) identities.add(state.identity);
        state.awaiting.forEach(source -> identities.add(source.identity()));
        state.cleanup.keySet().forEach(source -> identities.add(source.identity()));
        caching.watchHandoff(this, watched, identities); watched.clear(); watched.addAll(identities);
    }

    void memberChanged() {
        synchronized (cache) {
            if (closed) return;
            ClusterNode owner = caching.durableMember(state.identity);
            if (owner != null && !owner.id().equals(state.nodeId)) {
                State next = new State(state); next.nodeId = owner.id(); commit(next);
            }
            if (active != null && (!active.node.equals(caching.durableMember(active.source.identity()))
                    || active.node.getComSocket() != active.socket || !active.node.getComSocket().isActive())) cancelActive();
            if (retryTimer >= 0) { cache.getContext().cancel(retryTimer); retryTimer = -1; }
            progress();
        }
    }

    void progress() {
        synchronized (cache) {
            if (closed || !started || !localOwner()) return;
            if (state.awaiting.isEmpty() && !state.ready) {
                caching.replicationQueue().resumeOwnership(cache);
                if (!caching.replicationQueue().hasLocalPending(cache)) {
                    State next = new State(state); next.ready = true; commit(next);
                }
            }
            if (active == null && retryTimer < 0 && (!state.awaiting.isEmpty() || !state.cleanup.isEmpty())) caching.requestHandoff(this);
            caching.replicationQueue().wake(cache);
        }
    }

    void drive(Runnable release) {
        synchronized (cache) {
            if (closed || !localOwner() || active != null || retryTimer >= 0) { release.run(); return; }
            Source source = state.awaiting.stream().max(Comparator.comparingLong(Source::term)).orElse(null);
            String commitId = null;
            if (source == null) {
                source = state.cleanup.keySet().stream().filter(candidate -> available(caching.durableMember(candidate.identity())))
                        .findFirst().orElse(null);
                if (source != null) commitId = state.cleanup.get(source);
            }
            if (source == null) { release.run(); return; }
            ClusterNode node = caching.durableMember(source.identity());
            if (!available(node)) { release.run(); return; } // topology wakes this cache, no offline polling
            Call call = new Call(source, commitId, node, release); active = call;
            Request request = new Request(source, commitId, announcement());
            if (node.id().equals(cache.getContext().id())) {
                try { Object result = handle(request, cache.getContext().id()); completed(call, result, null); }
                catch (Exception error) { completed(call, null, error); }
                return;
            }
            CacheMessage<Object> message = new CacheMessage<>(); message.setCacheName(cache.getName());
            message.setId(call.id); message.setCode(TcpMessageCode.TCP_COM_CACHE_HANDOFF); message.setValue(request);
            try {
                call.timeout = cache.getContext().timer(ignored -> completed(call, null,
                        new java.util.concurrent.TimeoutException("Cache handoff response timed out")),
                        Math.max(1, caching.getCluster().getCommunicationSpi().getConfig().getMessageResponseTimeout()));
                caching.getCluster().getCommunicationSpi().send(node, message, reply -> {
                    if (reply.failed()) completed(call, null, reply.cause());
                    else if (reply.succeeded()) {
                        try {
                            CacheMessage<?> response = reply.deserializePayload();
                            completed(call, response.handoffResponse(), null);
                        } catch (Exception error) { completed(call, null, error); }
                    }
                });
            } catch (Exception error) { completed(call, null, error); }
        }
    }
    private boolean available(ClusterNode node) {
        return node != null && (node.id().equals(cache.getContext().id()) || node.getComSocket() != null && node.getComSocket().isActive());
    }

    Object handle(Request request, String sender) {
        synchronized (cache) {
            if (closed) throw new IllegalStateException("Cache handoff is closed");
            if (!Objects.equals(sender, request.authority().nodeId())) throw new IllegalStateException("Handoff requester is not the primary");
            accept(request.authority());
            if (request.source() == null) return fenceToken(announcement());
            if (!Objects.equals(request.source().identity(), localIdentity())) throw new IllegalStateException("Wrong handoff source");
            String id = state.exports.get(request.source());
            if (id == null) throw new IllegalStateException("No durable export for this primary term");
            if (request.commit() != null) {
                if (!id.equals(request.commit())) throw new IllegalStateException("Wrong handoff commit receipt");
                if (request.source().equals(state.activeExport) && !state.exportRetired && !localOwner()) {
                    State next = new State(state); next.exportRetired = true;
                    caching.replicationQueue().retireHandoff(cache, next); install(next);
                }
                return id;
            }
            Set<Source> dependencies = new LinkedHashSet<>(state.awaiting); dependencies.remove(request.source());
            List<CacheDurableStore.Pending> pending = request.source().equals(state.activeExport) && !state.exportRetired
                    ? caching.replicationQueue().exportHandoff(cache) : List.of();
            return new Batch(request.source(), id, pending, dependencies, new LinkedHashMap<>(state.covered), new LinkedHashMap<>(state.cleanup));
        }
    }

    private void completed(Call call, Object response, Throwable error) {
        synchronized (cache) {
            if (active != call) return;
            active = null;
            if (call.timeout >= 0) cache.getContext().cancel(call.timeout);
            caching.getCluster().getCommunicationSpi().cancelRequest(call.id);
            try {
                if (error == null && (state.term != call.term || !localOwner()
                        || !available(caching.durableMember(call.source.identity()))
                        || caching.durableMember(call.source.identity()).getComSocket() != call.socket))
                    throw new IllegalStateException("Cache handoff response belongs to an obsolete connection or owner");
                if (error != null) throw new IllegalStateException("Cache handoff request failed", error);
                if (call.commit != null) {
                    if (!call.commit.equals(response)) throw new IllegalStateException("Replica did not confirm handoff retirement");
                    State next = new State(state); next.cleanup.remove(call.source, call.commit); commit(next);
                } else {
                    if (!(response instanceof Batch batch) || !batch.source().equals(call.source)) throw new IllegalStateException("Invalid handoff batch");
                    importBatch(batch);
                }
                failures = 0;
            } catch (Exception failure) {
                failures++;
                if (failures == 1 || (failures & (failures - 1)) == 0)
                    System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING, "Cache handoff retained for retry: " + cache.getName(), failure);
                if (!closed && localOwner() && available(caching.durableMember(call.source.identity()))) {
                    var config = cache.getConfig().getReplication(); long delay = Math.min(config.getRetryDelayMs(), config.getMaxRetryDelayMs());
                    for (int i = 1; i < failures && delay < config.getMaxRetryDelayMs(); i++)
                        delay = delay > config.getMaxRetryDelayMs() / 2 ? config.getMaxRetryDelayMs() : delay * 2;
                    try { retryTimer = cache.getContext().timer(ignored -> { synchronized (cache) { retryTimer = -1; progress(); } }, delay); }
                    catch (RuntimeException schedulingFailure) { failure.addSuppressed(schedulingFailure); }
                }
            } finally { call.release.run(); }
            progress();
        }
    }

    void importBatch(Batch batch) {
        synchronized (cache) {
            if (!localOwner()) throw new IllegalStateException("Only the current primary can import an outbox");
            String previous = state.covered.get(batch.source());
            if (previous != null && !previous.equals(batch.transferId())) throw new IllegalStateException("Conflicting handoff id");
            State next = new State(state);
            merge(next.covered, batch.covered()); next.covered.put(batch.source(), batch.transferId());
            next.awaiting.addAll(batch.dependencies()); next.awaiting.removeAll(next.covered.keySet());
            merge(next.cleanup, batch.cleanup()); next.cleanup.put(batch.source(), batch.transferId());
            next.cleanup.keySet().removeIf(source -> source.identity().equals(localIdentity()));
            check(next);
            if (previous == null) caching.replicationQueue().importHandoff(cache, batch.pending(), next);
            else cache.durableStore.leadership(next);
            install(next);
        }
    }

    private void cancelActive() {
        if (active != null) {
            Call call = active; active = null;
            if (call.timeout >= 0) cache.getContext().cancel(call.timeout);
            caching.getCluster().getCommunicationSpi().cancelRequest(call.id); call.release.run();
        }
        if (retryTimer >= 0) { cache.getContext().cancel(retryTimer); retryTimer = -1; }
    }
    @Override public void close() {
        synchronized (cache) {
            if (closed) return; closed = true; cancelActive();
            caching.watchHandoff(this, watched, Set.of()); watched.clear();
        }
    }
}
