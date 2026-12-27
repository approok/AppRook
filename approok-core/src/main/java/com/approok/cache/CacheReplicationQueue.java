package com.approok.cache;

import com.approok.core.async.Future;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.socket.tcp.TCPMessageSocket;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** One outbox per Caching service: FIFO per cache/target, with a shared request budget and timer. */
final class CacheReplicationQueue implements AutoCloseable {
    private final Caching caching;
    private final LongSupplier clock;
    private final int maxInFlight;
    private final Object lock = new Object();
    private final Map<CacheWrapper<?>, CacheState> caches = new IdentityHashMap<>();
    private final Map<String, Set<Lane>> byNode = new HashMap<>();
    private final Map<String, Set<Lane>> byIdentity = new HashMap<>();
    private final Map<String, Set<CacheState>> fencedByNode = new HashMap<>();
    private final Set<String> unavailable = new HashSet<>();
    private final ArrayDeque<Lane> ready = new ArrayDeque<>();
    private final TreeSet<Cue> alarms = new TreeSet<>(Comparator.comparingLong((Cue cue) -> cue.at).thenComparingLong(cue -> cue.order));
    private long order;
    private long timerId = -1;
    private long timerAt = Long.MAX_VALUE;
    private long timerGeneration;
    private int inFlight;
    private boolean pumping;
    private boolean closed;

    CacheReplicationQueue(Caching caching) { this(caching, System::nanoTime, 64); }
    CacheReplicationQueue(Caching caching, LongSupplier clock, int maxInFlight) {
        this.caching = caching; this.clock = clock;
        if (maxInFlight <= 0) throw new IllegalArgumentException("maxInFlight must be positive");
        this.maxInFlight = maxInFlight;
    }

    /** Tracks replication lanes and progress for one cache. */
    private final class CacheState {
        final CacheWrapper<?> cache;
        final String stream;
        final Map<String, Lane> lanes = new HashMap<>();
        final Set<String> pausedNodes = new HashSet<>();
        final Map<String, Fence> fences = new HashMap<>();
        long sequence;
        long bytes;
        CacheState(CacheWrapper<?> cache) {
            this.cache = cache;
            stream = cache.durableStore == null ? UUID.randomUUID().toString() : cache.durableStore.state().stream;
            if (cache.durableStore != null) sequence = cache.durableStore.state().sequence;
        }
    }
    /** Maintains the ordered queue for one target within a cache. */
    private final class Lane {
        final CacheState state;
        String nodeId;
        final String identity;
        final String key;
        final ArrayDeque<CacheRemoteQueueEntry> entries = new ArrayDeque<>();
        Attempt attempt;
        Cue alarm;
        TCPMessageSocket lastSocket;
        boolean queued;
        boolean paused;
        boolean recoveredBlocked;
        Lane(CacheState state, String nodeId, String identity) {
            this.state = state; this.nodeId = nodeId; this.identity = identity;
            key = identity == null ? nodeId : identity;
        }
    }
    /** Identifies the leadership term and connection that a delivery attempt is bound to. */
    private record Fence(long term, String nodeId, TCPMessageSocket socket, long joinTime) {}

    void register(CacheWrapper<?> cache) {
        synchronized (lock) {
            if (closed) throw new IllegalStateException("Cache replication is closed");
            CacheState state = caches.computeIfAbsent(cache, CacheState::new);
            Map<String, ClusterNode> members = new HashMap<>();
            if (cache.getCluster() != null && cache.getCluster().getNodes() != null)
                for (ClusterNode member : cache.getCluster().getNodes().values())
                    if (member.getCacheReplicationIdentity() != null) members.put(member.getCacheReplicationIdentity(), member);
            for (CacheDurableStore.Pending pending : cache.durableStore.state().pending.values()) {
                CacheRemoteQueueEntry entry = new CacheRemoteQueueEntry(pending, state.stream);
                ClusterNode current = members.get(entry.targetIdentity);
                Lane lane = lane(state, current == null ? entry.getTargetNodeId() : current.id(), entry.targetIdentity);
                lane.entries.addLast(entry); lane.recoveredBlocked |= entry.blocked;
                cache.remoteQueueEntries().put(entry.index, entry); state.bytes += entry.getSizeBytes();
            }
            state.lanes.values().forEach(lane -> { sortLane(lane); offer(lane); });
        }
        requestPump();
    }

    private Lane lane(CacheState state, String nodeId, String identity) {
        String key = identity == null ? nodeId : identity;
        Lane existing = state.lanes.get(key);
        if (existing != null) return existing;
        Lane created = new Lane(state, nodeId, identity); created.paused = state.pausedNodes.contains(nodeId);
        state.lanes.put(key, created);
        byNode.computeIfAbsent(nodeId, ignored -> new HashSet<>()).add(created);
        if (identity != null) byIdentity.computeIfAbsent(identity, ignored -> new HashSet<>()).add(created);
        return created;
    }
    /** Tracks delivery of one queued operation through a replication lane. */
    private final class Attempt {
        final Lane lane;
        final CacheRemoteQueueEntry entry;
        final ClusterNode node;
        final TCPMessageSocket socket;
        final long joinTime;
        final long term;
        final boolean fencing;
        final String requestId = UUID.randomUUID().toString();
        CacheMessage<?> request;
        Attempt(Lane lane, ClusterNode node) {
            this.lane = lane; this.entry = lane.entries.getFirst(); this.node = node;
            socket = node.getComSocket(); joinTime = node.getJoinTime();
            term = lane.state.cache.primaryHandoff == null ? 0 : lane.state.cache.primaryHandoff.state.term;
            Fence fence = lane.state.fences.get(lane.key);
            fencing = term > 0 && !node.id().equals(caching.getContext().id())
                    && (fence == null || fence.term != term || fence.socket != socket || fence.joinTime != joinTime);
        }
    }
    /** Schedules when an eligible replication lane should be revisited. */
    private final class Cue {
        final Lane lane;
        final Attempt timeout;
        final long at;
        final long order = CacheReplicationQueue.this.order++;
        Cue(Lane lane, Attempt timeout, long delayMs) {
            this.lane = lane; this.timeout = timeout;
            at = clock.getAsLong() + TimeUnit.MILLISECONDS.toNanos(delayMs);
        }
    }

    /** null success means accepted while offline; online calls wait for their own ACK. */
    Future<AbstractInteractMessage> submit(CacheWrapper<?> cache, ClusterNode target, CacheMessage<?> message) {
        return submitBatch(cache, target, List.of(message)).getFirst();
    }

    /** Admission is atomic: a snapshot must never clear the replica then reject its replacement records. */
    List<Future<AbstractInteractMessage>> submitBatch(CacheWrapper<?> cache, ClusterNode target, List<CacheMessage<?>> messages) {
        try {
            var entries = prepareEntries(cache, List.of(target), messages);
            var result = admit(cache, entries, null, null);
            requestPump();
            return result.deliveries();
        } catch (Exception error) {
            return List.of(Future.failedFuture(error));
        }
    }

    record PutCommit<V>(V previous, List<Future<AbstractInteractMessage>> deliveries) {}

    /**
     * Commits the primary's local put and its complete fan-out. The caller holds the cache's
     * write lock. Delivery becomes eligible only after the committed value is visible locally.
     */
    <V> PutCommit<V> commitPrimaryPut(CacheWrapper<V> cache, Object key, V value,
            List<ClusterNode> replicas, CacheMessage<?> message) {
        var entries = prepareEntries(cache, replicas, List.of(message));
        var result = admit(cache, entries, Objects.requireNonNull(key), Objects.requireNonNull(value));
        requestPump();
        return result;
    }

    private List<CacheRemoteQueueEntry> prepareEntries(CacheWrapper<?> cache, List<ClusterNode> targets,
            List<CacheMessage<?>> messages) {
        List<CacheRemoteQueueEntry> entries = new ArrayList<>();
        CacheReplicationConfig config = cache.getConfig().getReplication();
        if ((long) targets.size() * messages.size() > config.getMaxPendingEntries())
            throw new IllegalStateException("Cache replication batch exceeds entry capacity");
        Set<String> destinations = new HashSet<>();
        long bytes = 0;
        for (ClusterNode target : targets) {
            String nodeId = Objects.requireNonNull(target.id());
            String identity = target.getCacheReplicationIdentity();
            if (cache.durableStore != null && identity == null)
                throw new IllegalStateException("Durable replication requires a persistent target identity");
            if (!destinations.add(identity == null ? nodeId : identity))
                throw new IllegalStateException("Duplicate cache replication destination: " + nodeId);
            for (CacheMessage<?> message : messages) {
                CacheRemoteQueueEntry entry = new CacheRemoteQueueEntry(nodeId, message);
                entry.targetIdentity = identity;
                if (entry.getSizeBytes() > config.getMaxPendingBytes() - bytes)
                    throw new IllegalStateException("Cache replication batch exceeds byte capacity");
                bytes += entry.getSizeBytes();
                entries.add(entry);
            }
        }
        return entries;
    }

    private <V> PutCommit<V> admit(CacheWrapper<V> cache, List<CacheRemoteQueueEntry> entries,
            Object localKey, V localValue) {
        synchronized (lock) {
            if (closed) throw new IllegalStateException("Cache replication is closed");
            if (cache.replicationDisposed) throw new IllegalStateException("Cache is disposed: " + cache.getName());
            if (!isPrimary(cache)) throw new IllegalStateException("Only the current primary can replicate cache " + cache.getName());
            if (cache.primaryHandoff != null) cache.primaryHandoff.requireWritable();
            CacheState state = caches.computeIfAbsent(cache, CacheState::new);
            long bytes = 0;
            for (CacheRemoteQueueEntry entry : entries) {
                String targetKey = entry.targetIdentity == null ? entry.getTargetNodeId() : entry.targetIdentity;
                Lane lane = state.lanes.get(targetKey);
                if (lane != null && !lane.entries.isEmpty() && lane.entries.getFirst().blocked)
                    throw new IllegalStateException("Cache replication is blocked for node " + entry.getTargetNodeId());
                bytes += entry.getSizeBytes();
            }
            CacheReplicationConfig config = cache.getConfig().getReplication();
            if (entries.size() > config.getMaxPendingEntries() - cache.remoteQueueEntries().size()
                    || bytes > config.getMaxPendingBytes() - state.bytes)
                throw new IllegalStateException("Cache replication capacity exceeded for " + cache.getName());

            long sequence = state.sequence;
            for (CacheRemoteQueueEntry entry : entries) {
                entry.stream = state.stream;
                entry.sequence = ++sequence;
                entry.index = sequence;
                entry.operationTerm = cache.primaryHandoff == null ? 0 : cache.primaryHandoff.state.term;
            }
            V previous = null;
            if (localValue != null) {
                var journal = Objects.requireNonNull(cache.durableStore, "Primary put requires a cache journal");
                var mutation = new CacheDurableStore.Mutation(localKey, localValue, null, false, null, null);
                journal.mutateAndEnqueue(mutation, entries);
                previous = cache.store().put(localKey, localValue);
            } else if (cache.durableStore != null) {
                cache.durableStore.enqueue(entries);
            }
            state.sequence = sequence;
            state.bytes += bytes;

            List<Future<AbstractInteractMessage>> results = new ArrayList<>();
            for (CacheRemoteQueueEntry entry : entries) {
                Lane lane = lane(state, entry.getTargetNodeId(), entry.targetIdentity);
                lane.entries.addLast(entry);
                cache.remoteQueueEntries().put(entry.index, entry);
                results.add(connected(lane) ? entry.completion : Future.succeededFuture(null));
                offer(lane);
            }
            return new PutCommit<>(previous, results);
        }
    }

    private boolean isPrimary(CacheWrapper<?> cache) {
        return Objects.equals(cache.getPrimaryNodeId(), caching.getContext().id());
    }
    private ClusterNode node(Lane lane) {
        if (lane.identity != null && lane.identity.equals(caching.getContext().getCacheReplicationIdentity())) return caching.getContext();
        var cluster = lane.state.cache.getCluster();
        ClusterNode current = cluster == null || cluster.getNodes() == null ? null : cluster.getNodes().get(lane.nodeId);
        return current != null && (lane.identity == null || Objects.equals(lane.identity, current.getCacheReplicationIdentity())) ? current : null;
    }
    private boolean connected(Lane lane) {
        ClusterNode current = node(lane);
        return !unavailable.contains(lane.nodeId) && current != null
                && (current.id().equals(caching.getContext().id()) || current.getComSocket() != null && current.getComSocket().isActive());
    }
    private void offer(Lane lane) {
        if (!closed && !lane.queued && !lane.paused && lane.attempt == null && lane.alarm == null
                && !lane.entries.isEmpty() && !lane.entries.getFirst().blocked && isPrimary(lane.state.cache)
                && (lane.state.cache.primaryHandoff == null || lane.state.cache.primaryHandoff.canDispatch()) && connected(lane)) {
            lane.queued = true; ready.addLast(lane);
        }
    }
    private void requestPump() {
        synchronized (lock) {
            if (closed || pumping || ready.isEmpty() || inFlight >= maxInFlight) return;
            pumping = true;
        }
        try { caching.getContext().runOnContext(ignored -> pump()); }
        catch (RuntimeException error) { halt(error); }
    }
    private void pump() {
        try {
            for (int budget = 64; budget > 0; budget--) {
                Attempt attempt;
                synchronized (lock) {
                    if (closed || ready.isEmpty() || inFlight >= maxInFlight) break;
                    Lane lane = ready.removeFirst(); lane.queued = false;
                    if (lane.paused || lane.entries.isEmpty() || lane.attempt != null || lane.alarm != null
                            || lane.entries.getFirst().blocked || !connected(lane) || !isPrimary(lane.state.cache)
                            || lane.state.cache.primaryHandoff != null && !lane.state.cache.primaryHandoff.canDispatch()) continue;
                    attempt = new Attempt(lane, node(lane));
                    lane.attempt = attempt; lane.lastSocket = attempt.socket;
                    attempt.entry.attempts++; inFlight++;
                    if (lane.state.cache.durableStore != null) lane.state.cache.durableStore.update(List.of(attempt.entry));
                    lane.alarm = new Cue(lane, attempt, Math.max(1, caching.getCluster().getCommunicationSpi()
                            .getConfig().getMessageResponseTimeout()));
                    alarms.add(lane.alarm); armTimer();
                }
                try {
                    attempt.request = attempt.entry.getMessage();
                    attempt.request.setId(attempt.requestId);
                    attempt.request.setPrimaryNodeId(attempt.lane.state.cache.getPrimaryNodeId());
                    attempt.request.setDurableReplication(attempt.lane.state.cache.durableStore != null);
                    attempt.request.setDurableReceipt(false);
                    if (attempt.lane.state.cache.primaryHandoff != null) {
                        attempt.request.setPrimaryTerm(attempt.lane.state.cache.primaryHandoff.state.term);
                        attempt.request.setPrimaryIdentity(attempt.lane.state.cache.primaryHandoff.state.identity);
                    }
                    if (attempt.fencing) {
                        attempt.request.setCode(com.approok.core.type.TcpMessageCode.TCP_COM_CACHE_HANDOFF);
                        ((CacheMessage<Object>) attempt.request).setValue(new CachePrimaryHandoff.Request(null, null,
                                attempt.lane.state.cache.primaryHandoff.announcement()));
                    }
                    synchronized (lock) { if (attempt.lane.attempt != attempt) continue; }
                    if (!isPrimary(attempt.lane.state.cache)) {
                        finish(attempt, null, new IllegalStateException("Cache primary changed before replication"));
                        continue;
                    }
                    if (attempt.node.id().equals(caching.getContext().id())) {
                        attempt.request.setNodeId(caching.getContext().id());
                        Object removed = attempt.lane.state.cache.applyReplication(attempt.request);
                        CacheMessage<Object> ack = new CacheMessage<>(); ack.setReplicationStream(attempt.entry.stream);
                        ack.setReplicationSequence(attempt.entry.sequence); ack.setDurableReceipt(attempt.request.isDurableReceipt());
                        ack.setPrimaryTerm(attempt.request.getPrimaryTerm()); ack.setPrimaryIdentity(attempt.request.getPrimaryIdentity());
                        com.approok.core.buffer.Buffer keys = com.approok.core.buffer.Buffer.buffer(org.apache.commons.lang3.SerializationUtils.serialize(
                                (java.io.Serializable) (removed == null ? new ArrayList<>() : removed)));
                        try { ack.setPayload(keys); } finally { keys.release(); }
                        com.approok.core.buffer.Buffer body = ack.serialize();
                        try { finish(attempt, new com.approok.core.message.TCPMessage(body)
                                .setStatus(com.approok.core.type.AsyncMessageStatus.SUCCEEDED), null); }
                        finally { body.release(); }
                    } else caching.getCluster().getCommunicationSpi().send(attempt.node, attempt.request, reply -> {
                        if (reply.failed()) finish(attempt, null, reply.cause());
                        else if (reply.succeeded()) finish(attempt, reply, null);
                    });
                } catch (Exception error) { finish(attempt, null, error); }
            }
        } catch (RuntimeException error) { halt(error); }
        finally {
            synchronized (lock) { pumping = false; }
        }
        requestPump();
    }

    private void finish(Attempt attempt, AbstractInteractMessage reply, Throwable error) {
        List<Runnable> notifications = new ArrayList<>();
        synchronized (lock) { if (attempt.lane.attempt != attempt) return; }
        if (error == null) {
            try { validateAck(attempt, reply); }
            catch (Exception invalidAck) { error = invalidAck; }
        }
        synchronized (lock) {
            Lane lane = attempt.lane;
            if (lane.attempt != attempt) return;
            lane.attempt = null; inFlight--;
            removeAlarm(lane);
            ClusterNode current = node(lane);
            if (error == null && (!isPrimary(lane.state.cache) || !connected(lane)
                    || lane.state.cache.primaryHandoff != null && lane.state.cache.primaryHandoff.state.term != attempt.term
                    || current.getComSocket() != attempt.socket || current.getJoinTime() != attempt.joinTime))
                error = new IllegalStateException("ACK belongs to an obsolete cache connection or primary");
            if (error == null && !attempt.fencing && lane.state.cache.durableStore != null) {
                try { lane.state.cache.durableStore.acknowledge(attempt.entry.index); }
                catch (RuntimeException storageFailure) { error = storageFailure; attempt.entry.attempts = Integer.MAX_VALUE; }
            }
            if (error == null && attempt.fencing) {
                Fence previous = lane.state.fences.put(lane.key, new Fence(attempt.term, lane.nodeId, attempt.socket, attempt.joinTime));
                if (previous != null && !previous.nodeId.equals(lane.nodeId)) removeFenceIndex(previous.nodeId, lane.state);
                fencedByNode.computeIfAbsent(lane.nodeId, ignored -> new HashSet<>()).add(lane.state);
                attempt.entry.attempts = 0; offer(lane);
            } else if (error == null) {
                lane.entries.removeFirst();
                lane.state.cache.remoteQueueEntries().remove(attempt.entry.index, attempt.entry);
                lane.state.bytes -= attempt.entry.getSizeBytes(); attempt.entry.delivered = true;
                notifications.add(() -> attempt.entry.completion.tryComplete(reply));
                if (lane.entries.isEmpty()) removeLane(lane); else offer(lane);
                if (lane.state.cache.primaryHandoff != null) notifications.add(lane.state.cache.primaryHandoff::progress);
            } else {
                attempt.entry.lastFailure = error;
                if (!isPrimary(lane.state.cache) || attempt.entry.attempts >= lane.state.cache.getConfig().getReplication().getMaxAttempts()) {
                    Throwable failure = error;
                    lane.entries.forEach(entry -> { entry.blocked = true; entry.lastFailure = failure;
                        notifications.add(() -> entry.completion.tryFail(failure)); });
                    persistDiagnostics(lane);
                    System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING,
                            "Cache replication blocked: " + lane.state.cache.getName() + " -> " + lane.nodeId, error);
                } else if (connected(lane)) {
                    lane.alarm = new Cue(lane, null, retryDelay(lane)); alarms.add(lane.alarm);
                }
            }
            armTimer();
        }
        caching.getCluster().getCommunicationSpi().cancelRequest(attempt.requestId);
        notifications.forEach(Runnable::run);
        requestPump();
    }
    private void validateAck(Attempt attempt, AbstractInteractMessage reply) {
        if (reply.payloadLength() == 0) throw new IllegalStateException("Replica did not acknowledge ordered replication");
        Object decoded = reply.deserializePayload();
        if (!(decoded instanceof CacheMessage<?> ack)
                || !Objects.equals(ack.getReplicationStream(), attempt.entry.stream)
                || ack.getReplicationSequence() != attempt.entry.sequence)
            throw new IllegalStateException("Replica did not acknowledge the replication stream and sequence");
        if (attempt.lane.state.cache.durableStore != null && !ack.isDurableReceipt())
            throw new IllegalStateException("Replica did not durably acknowledge the operation");
        if (attempt.lane.state.cache.primaryHandoff != null && (ack.getPrimaryTerm() != attempt.term
                || !Objects.equals(ack.getPrimaryIdentity(), attempt.request.getPrimaryIdentity())))
            throw new IllegalStateException("Replica acknowledged a different primary term");
        if (attempt.fencing && !Objects.equals(ack.getValue(), CachePrimaryHandoff.fenceToken(attempt.lane.state.cache.primaryHandoff.announcement())))
            throw new IllegalStateException("Replica did not confirm the primary fence");
    }

    private long retryDelay(Lane lane) {
        CacheReplicationConfig config = lane.state.cache.getConfig().getReplication();
        long delay = Math.min(config.getRetryDelayMs(), config.getMaxRetryDelayMs());
        for (int i = 1; i < lane.entries.getFirst().attempts && delay < config.getMaxRetryDelayMs(); i++)
            delay = delay > config.getMaxRetryDelayMs() / 2 ? config.getMaxRetryDelayMs() : delay * 2;
        long jitter = ThreadLocalRandom.current().nextLong(Math.min(delay / 4, config.getMaxRetryDelayMs() - delay) + 1);
        return delay + jitter;
    }
    private void removeAlarm(Lane lane) { if (lane.alarm != null) alarms.remove(lane.alarm); lane.alarm = null; }
    private void removeLane(Lane lane) {
        lane.state.lanes.remove(lane.key);
        if (lane.identity != null) {
            Set<Lane> identities = byIdentity.get(lane.identity);
            if (identities != null) { identities.remove(lane); if (identities.isEmpty()) byIdentity.remove(lane.identity); }
        }
        Set<Lane> lanes = byNode.get(lane.nodeId);
        if (lanes != null) { lanes.remove(lane); if (lanes.isEmpty()) { byNode.remove(lane.nodeId); unavailable.remove(lane.nodeId); } }
    }
    /** Only lanes affected by this topology event are visited. Offline nodes need no polling timer. */
    void nodeReady(String id, boolean explicitRetry) {
        List<Attempt> obsolete = new ArrayList<>();
        synchronized (lock) {
            ClusterNode member = caching.getCluster().getNodes().get(id);
            String identity = member == null ? null : member.getCacheReplicationIdentity();
            if (identity != null) for (Lane lane : new ArrayList<>(byIdentity.getOrDefault(identity, Set.of()))) {
                if (!lane.nodeId.equals(id) && lane.attempt != null) obsolete.add(lane.attempt);
                else if (!lane.nodeId.equals(id)) {
                    Set<Lane> old = byNode.get(lane.nodeId);
                    if (old != null) { old.remove(lane); if (old.isEmpty()) byNode.remove(lane.nodeId); }
                    unavailable.remove(lane.nodeId); lane.nodeId = id;
                    byNode.computeIfAbsent(id, ignored -> new HashSet<>()).add(lane);
                }
            }
            unavailable.remove(id);
            for (Lane lane : new ArrayList<>(byNode.getOrDefault(id, Set.of()))) {
                if (lane.attempt != null || lane.entries.isEmpty() || !isPrimary(lane.state.cache)) continue;
                ClusterNode current = node(lane);
                boolean newConnection = current != null && current.getComSocket() != lane.lastSocket;
                if (explicitRetry || (newConnection && !lane.recoveredBlocked)) {
                    removeAlarm(lane);
                    lane.entries.forEach(entry -> entry.blocked = false);
                    lane.entries.getFirst().attempts = 0;
                    lane.recoveredBlocked = false;
                    persistDiagnostics(lane);
                }
                offer(lane);
            }
            armTimer();
        }
        if (!obsolete.isEmpty()) {
            obsolete.forEach(attempt -> finish(attempt, null, new IllegalStateException("Cache target restarted during delivery")));
            nodeReady(id, explicitRetry);
        }
        requestPump();
    }
    void nodeUnavailable(String id) {
        List<Attempt> attempts = new ArrayList<>();
        synchronized (lock) {
            Set<CacheState> fenced = fencedByNode.remove(id);
            if (fenced != null) fenced.forEach(state -> state.fences.values().removeIf(fence -> fence.nodeId.equals(id)));
            if (byNode.containsKey(id)) unavailable.add(id);
            for (Lane lane : byNode.getOrDefault(id, Set.of())) {
                if (lane.attempt != null) attempts.add(lane.attempt); else removeAlarm(lane);
            }
            armTimer();
        }
        attempts.forEach(attempt -> finish(attempt, null, new IllegalStateException("Cache target left the cluster")));
    }
    void pause(CacheWrapper<?> cache, String id, boolean paused) {
        synchronized (lock) {
            // A remote create can finish after the local cache or the whole queue was closed.
            if (closed || cache.replicationDisposed) return;
            CacheState state = caches.computeIfAbsent(cache, CacheState::new);
            if (paused) state.pausedNodes.add(id); else state.pausedNodes.remove(id);
            for (Lane lane : state.lanes.values())
                if (lane.nodeId.equals(id)) { lane.paused = paused; if (!paused) offer(lane); }
        }
        requestPump();
    }

    void ownershipChanged(CacheWrapper<?> cache) {
        if (isPrimary(cache)) return;
        List<Attempt> attempts = new ArrayList<>();
        List<CacheRemoteQueueEntry> blocked = new ArrayList<>();
        Throwable error = new IllegalStateException("Cache primary changed before delivery");
        synchronized (lock) {
            CacheState state = caches.get(cache);
            if (state == null) return;
            for (Lane lane : state.lanes.values()) {
                if (lane.attempt != null) attempts.add(lane.attempt);
                else {
                    removeAlarm(lane);
                    lane.entries.forEach(entry -> { entry.blocked = true; entry.lastFailure = error; blocked.add(entry); });
                    persistDiagnostics(lane);
                }
            }
            armTimer();
        }
        attempts.forEach(attempt -> finish(attempt, null, error));
        blocked.forEach(entry -> entry.completion.tryFail(error));
    }

    void wake(CacheWrapper<?> cache) {
        synchronized (lock) { CacheState state = caches.get(cache); if (state != null) state.lanes.values().forEach(this::offer); }
        requestPump();
    }
    void resumeOwnership(CacheWrapper<?> cache) {
        synchronized (lock) {
            CacheState state = caches.get(cache);
            if (state == null) return;
            for (Lane lane : state.lanes.values()) {
                if (lane.attempt != null) continue;
                lane.entries.forEach(entry -> { entry.blocked = false; entry.attempts = 0; }); lane.recoveredBlocked = false; offer(lane);
            }
        }
        requestPump();
    }
    boolean hasLocalPending(CacheWrapper<?> cache) {
        synchronized (lock) {
            CacheState state = caches.get(cache);
            return state != null && state.lanes.values().stream().anyMatch(lane -> Objects.equals(lane.identity,
                    caching.getContext().getCacheReplicationIdentity()) && !lane.entries.isEmpty());
        }
    }
    List<CacheDurableStore.Pending> exportHandoff(CacheWrapper<?> cache) {
        synchronized (lock) {
            return cache.remoteQueueEntries().values().stream().sorted(Comparator.comparingLong(entry -> entry.index))
                    .map(CacheRemoteQueueEntry::pending).toList();
        }
    }
    private String operationKey(CacheRemoteQueueEntry entry) { return entry.targetIdentity + ":" + entry.stream + ":" + entry.sequence; }
    private void sortLane(Lane lane) {
        var ordered = new ArrayList<>(lane.entries);
        ordered.sort(Comparator.comparingLong((CacheRemoteQueueEntry entry) -> entry.operationTerm)
                .thenComparingLong(entry -> entry.sequence).thenComparing(entry -> entry.stream));
        lane.entries.clear(); lane.entries.addAll(ordered);
    }
    void importHandoff(CacheWrapper<?> cache, List<CacheDurableStore.Pending> pending, CachePrimaryHandoff.State leadership) {
        synchronized (lock) {
            if (closed || !isPrimary(cache)) throw new IllegalStateException("Cache is not the active primary");
            CacheState state = caches.computeIfAbsent(cache, CacheState::new);
            if (state.lanes.values().stream().anyMatch(lane -> lane.attempt != null))
                throw new IllegalStateException("Cannot import during active cache delivery");
            Set<String> existing = new HashSet<>(); cache.remoteQueueEntries().values().forEach(entry -> existing.add(operationKey(entry)));
            List<CacheRemoteQueueEntry> entries = new ArrayList<>(); long bytes = 0;
            for (CacheDurableStore.Pending record : pending) {
                CacheRemoteQueueEntry entry = new CacheRemoteQueueEntry(record, state.stream);
                if (entry.targetIdentity == null || entry.stream == null || entry.sequence <= 0 || entry.operationTerm >= leadership.term)
                    throw new IllegalStateException("Invalid transferred cache operation");
                if (!existing.add(operationKey(entry))) continue;
                entry.index = state.sequence + entries.size() + 1; entry.attempts = 0; entry.blocked = false;
                entries.add(entry); bytes += entry.getSizeBytes();
            }
            var config = cache.getConfig().getReplication();
            if (entries.size() > config.getMaxPendingEntries() - cache.remoteQueueEntries().size() || bytes > config.getMaxPendingBytes() - state.bytes)
                throw new IllegalStateException("Transferred outbox exceeds cache capacity");
            cache.durableStore.importHandoff(entries, leadership);
            for (CacheRemoteQueueEntry entry : entries) {
                ClusterNode current = caching.durableMember(entry.targetIdentity);
                Lane lane = lane(state, current == null ? entry.getTargetNodeId() : current.id(), entry.targetIdentity);
                lane.entries.addLast(entry); cache.remoteQueueEntries().put(entry.index, entry);
            }
            state.sequence += entries.size(); state.bytes += bytes;
            for (Lane lane : state.lanes.values()) {
                sortLane(lane);
            }
        }
    }
    void retireHandoff(CacheWrapper<?> cache, CachePrimaryHandoff.State leadership) {
        List<CacheRemoteQueueEntry> retired;
        synchronized (lock) {
            CacheState state = caches.get(cache);
            if (isPrimary(cache)) throw new IllegalStateException("Cannot retire the active primary outbox");
            retired = new ArrayList<>(cache.remoteQueueEntries().values());
            if (state != null && state.lanes.values().stream().anyMatch(lane -> lane.attempt != null))
                throw new IllegalStateException("Cannot retire an active cache attempt");
            cache.durableStore.retireHandoff(retired.stream().map(entry -> entry.index).toList(), leadership);
            if (state != null) for (Lane lane : new ArrayList<>(state.lanes.values())) {
                removeAlarm(lane); ready.remove(lane); lane.queued = false; removeLane(lane);
            }
            cache.remoteQueueEntries().clear(); if (state != null) state.bytes = 0; armTimer();
        }
        retired.forEach(entry -> { entry.handedOff = true; entry.completion.tryComplete(null); });
    }

    private void armTimer() {
        long first = alarms.isEmpty() ? Long.MAX_VALUE : alarms.first().at;
        if (first == timerAt) return;
        if (timerId >= 0) caching.getContext().cancel(timerId);
        timerId = -1; timerAt = first; long generation = ++timerGeneration;
        if (first == Long.MAX_VALUE || closed) return;
        long delay = Math.max(1, TimeUnit.NANOSECONDS.toMillis(Math.max(0, first - clock.getAsLong())) + 1);
        timerId = caching.getContext().timer(ignored -> alarmsDue(generation), delay);
    }
    private void alarmsDue(long generation) {
        List<Attempt> timedOut = new ArrayList<>();
        synchronized (lock) {
            if (closed || generation != timerGeneration) return;
            timerId = -1; timerAt = Long.MAX_VALUE;
            while (!alarms.isEmpty() && alarms.first().at <= clock.getAsLong()) {
                Cue cue = alarms.pollFirst();
                if (cue.lane.alarm != cue) continue;
                cue.lane.alarm = null;
                if (cue.timeout != null) timedOut.add(cue.timeout); else offer(cue.lane);
            }
            armTimer();
        }
        timedOut.forEach(attempt -> finish(attempt, null, new java.util.concurrent.TimeoutException("Cache delivery ACK timed out")));
        requestPump();
    }

    void dispose(CacheWrapper<?> cache) { dispose(cache, true); }
    private void dispose(CacheWrapper<?> cache, boolean discard) {
        List<Attempt> cancel = new ArrayList<>();
        List<CacheRemoteQueueEntry> discarded = new ArrayList<>();
        synchronized (lock) {
            CacheState state = caches.get(cache);
            if (discard && state != null && cache.durableStore != null) cache.durableStore.discard();
            // Mark even a cache with no lanes under the same lock as its first pause.
            if (discard) cache.replicationDisposed = true;
            if (state == null) return;
            caches.remove(cache);
            for (Fence fence : new ArrayList<>(state.fences.values())) removeFenceIndex(fence.nodeId, state);
            state.fences.clear();
            for (Lane lane : new ArrayList<>(state.lanes.values())) {
                removeAlarm(lane); removeLane(lane);
                if (lane.attempt != null) { cancel.add(lane.attempt); lane.attempt = null; inFlight--; }
                discarded.addAll(lane.entries); lane.entries.clear(); ready.remove(lane);
            }
            cache.remoteQueueEntries().clear(); armTimer();
            if (discard && cache.durableStore != null) { cache.durableStore.close(); cache.durableStore = null; }
        }
        cancel.forEach(attempt -> caching.getCluster().getCommunicationSpi().cancelRequest(attempt.requestId));
        discarded.forEach(entry -> entry.completion.tryFail(new IllegalStateException("Cache disposed before delivery")));
        requestPump();
    }
    /** Unexpected scheduler errors retain data and require an explicit retry after recovery. */
    private void halt(Throwable error) {
        List<Attempt> cancelled = new ArrayList<>();
        List<CacheRemoteQueueEntry> blocked = new ArrayList<>();
        synchronized (lock) {
            for (CacheState state : caches.values()) {
                for (Lane lane : state.lanes.values()) {
                    removeAlarm(lane);
                    if (lane.attempt != null) { cancelled.add(lane.attempt); lane.attempt = null; inFlight--; }
                    lane.queued = false;
                    lane.entries.forEach(entry -> { entry.blocked = true; entry.lastFailure = error; blocked.add(entry); });
                    persistDiagnostics(lane);
                }
            }
            ready.clear(); pumping = false; armTimer();
        }
        cancelled.forEach(attempt -> caching.getCluster().getCommunicationSpi().cancelRequest(attempt.requestId));
        blocked.forEach(entry -> entry.completion.tryFail(error));
        System.getLogger(getClass().getName()).log(System.Logger.Level.ERROR, "Cache delivery suspended; records retained", error);
    }

    @Override public void close() {
        List<CacheWrapper<?>> all;
        synchronized (lock) {
            if (closed) return;
            closed = true; all = new ArrayList<>(caches.keySet());
        }
        all.forEach(cache -> dispose(cache, false));
    }

    private void persistDiagnostics(Lane lane) {
        if (lane.state.cache.durableStore == null) return;
        try { lane.state.cache.durableStore.update(new ArrayList<>(lane.entries)); }
        catch (RuntimeException error) {
            lane.entries.forEach(entry -> { entry.blocked = true; entry.lastFailure = error; });
            lane.recoveredBlocked = true;
            System.getLogger(getClass().getName()).log(System.Logger.Level.ERROR, "Cache journal unavailable; delivery blocked", error);
        }
    }
    private void removeFenceIndex(String id, CacheState state) {
        Set<CacheState> owners = fencedByNode.get(id);
        if (owners != null) { owners.remove(state); if (owners.isEmpty()) fencedByNode.remove(id); }
    }
}
