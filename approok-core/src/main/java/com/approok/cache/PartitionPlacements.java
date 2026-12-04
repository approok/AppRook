package com.approok.cache;

import com.approok.core.async.Future;
import com.approok.core.async.Promise;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.Json;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.TCPMessage;
import com.approok.core.type.CacheMode;
import com.approok.core.type.TcpMessageCode;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

/** Stores routing metadata and coordinates verified transfers at the pinned authority. */
final class PartitionPlacements {
    private static final long INITIAL_VERSION = 1;
    private static final int MAX_NAME_BYTES = 1024;
    private static final int MAX_PLACEMENT_BYTES = 1024 * 1024;
    private static final String PLACEMENT_KEY = "placement";
    private static final String TRANSFER_KEY = "primaryTransfer";
    private static final int MAX_TRANSFER_BYTES = 4096;

    private enum Step { FREEZE, PREPARE, INSTALL }
    private record Transfer(PartitionPrimaryJournal.Scope scope, long term, String source, String target) {}
    private record Command(Transfer transfer, Step step, long sequence) {}
    private record Progress(PartitionPlacement placement, Transfer transfer, Long fence) {}
    private final Caching caching;
    private final Map<PartitionPrimaryJournal.Scope, PartitionPrimaryJournal> localPartitions = new HashMap<>();
    private final Set<String> activeTransfers = ConcurrentHashMap.newKeySet();
    // Entries are evicted before writing any change to the journal on this same worker.
    private final LinkedHashMap<String, PartitionPlacement> recent = new LinkedHashMap<>(8, 0.75f, true);
    private volatile Thread workerThread;
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(32), action -> {
                Thread thread = Thread.ofPlatform().daemon().name("approok-cache-placement").unstarted(action);
                workerThread = thread;
                return thread;
            });
    private final Object lifecycle = new Object();
    private final Set<Promise<?>> pending = new HashSet<>();
    private final Promise<Void> stopped = Promise.promise();
    private boolean executing;
    private volatile boolean closed;

    private record Expected(String name, String authority, String strategy, int partitions, int copies) {
        PartitionPlacement validate(PartitionPlacement placement) {
            if (placement == null || !name.equals(placement.cacheName()) || !authority.equals(placement.authorityIdentity())
                    || !strategy.equals(placement.keyStrategy())
                    || partitions != placement.partitions().size() || copies != placement.partitions().getFirst().size())
                throw new IllegalStateException("Recorded partition placement disagrees with the cache configuration");
            return placement;
        }
    }

    PartitionPlacements(Caching caching) { this.caching = caching; }

    boolean onWorkerThread() { return Thread.currentThread() == workerThread; }

    Future<PartitionPlacement> publish(CacheConfig<?> config, PartitionKeyStrategy strategy) {
        try {
            // Copy caller-owned configuration before scheduling disk work.
            if (config instanceof QueueCacheConfig<?>)
                throw new IllegalArgumentException("Partition placement requires a map cache");
            CacheConfig<?> frozen = Json.decodeValue(Json.encode(config), CacheConfig.class);
            Expected expected = expectation(frozen);
            if (strategy == null || !expected.strategy().equals(strategy.id()))
                throw new IllegalArgumentException("Partition key strategy does not match the configuration");
            return onWorker(() -> publishInitial(expected, frozen, strategy));
        } catch (Exception error) {
            return Future.failedFuture(error);
        }
    }

    Future<PartitionPlacement> resolve(CacheConfig<?> config) {
        Promise<PartitionPlacement> result = Promise.promise();
        try {
            Expected expected = expectation(config);
            ClusterNode authority = authority(expected.authority());
            if (authority.id().equals(caching.getContext().id()))
                return onWorker(() -> expected.validate(read(expected.name())));
            synchronized (lifecycle) {
                if (closed) return Future.failedFuture("Partition placements are closed");
                pending.add(result);
            }
            result.onComplete(ignored -> { synchronized (lifecycle) { pending.remove(result); } });
            Buffer payload = Buffer.buffer(expected.name());
            try {
                var request = new TCPMessage(payload).setCode(TcpMessageCode.TCP_COM_CACHE_PLACEMENT);
                caching.getCluster().getCommunicationSpi().send(authority, request, reply -> {
                    if (reply.failed()) { result.tryFail(reply.cause()); return; }
                    if (!reply.succeeded()) return;
                    try {
                        if (reply.getCode() != TcpMessageCode.TCP_COM_CACHE_PLACEMENT_REPLY
                                || !authority.id().equals(reply.getNodeId())
                                || reply.payloadLength() == 0 || reply.payloadLength() > MAX_PLACEMENT_BYTES)
                            throw new IllegalStateException("Invalid partition placement response");
                        onWorker(() -> {
                            if (authority(expected.authority()) != authority)
                                throw new IllegalStateException("Obsolete partition authority");
                            Buffer response = reply.getPayload();
                            try {
                                var placement = expected.validate(Json.decodeValue(response, PartitionPlacement.class));
                                caching.acceptResolvedPlacement(expected.name());
                                return placement;
                            }
                            finally { response.release(); }
                        }).onComplete(decoded -> {
                            if (decoded.failed()) result.tryFail(decoded.cause());
                            else result.tryComplete(decoded.result());
                        });
                    } catch (Exception error) { result.tryFail(error); }
                });
            } finally { payload.release(); }
        } catch (Exception error) { result.tryFail(error); }
        return result.future();
    }

    Future<Buffer> receive(AbstractInteractMessage message) {
        if (message.payloadLength() == 0 || message.payloadLength() > MAX_NAME_BYTES)
            return Future.failedFuture("Invalid partition placement lookup");
        Buffer payload = message.getPayload();
        try {
            String name = checkedName(payload.getString(0, payload.length()));
            return onWorker(() -> Json.encodeToBuffer(read(name)));
        } catch (Exception error) {
            return Future.failedFuture(error);
        } finally { if (payload != null) payload.release(); }
    }

    private ClusterNode authority(String identity) {
        List<ClusterNode> targets = caching.getCluster().getNodes().values().stream()
                .filter(node -> identity.equals(node.getCacheReplicationIdentity())).limit(2).toList();
        if (targets.size() != 1) throw new IllegalStateException("Partition placement authority is unavailable or ambiguous");
        return targets.getFirst();
    }

    private Expected expectation(CacheConfig<?> config) {
        if (closed) throw new IllegalStateException("Partition placements are closed");
        if (!caching.clustered || config.getCacheMode() != CacheMode.PARTITIONED || config instanceof QueueCacheConfig<?>)
            throw new IllegalArgumentException("Partition placement requires a clustered PARTITIONED map cache");
        PartitioningConfig options = config.getPartitioning();
        if (options == null || !options.isEnabled())
            throw new IllegalArgumentException("Partitioning must be enabled");
        String name = checkedName(config.getName());
        requireUnused(name);
        String authority = options.getLayoutAuthorityIdentity();
        if (authority == null) throw new IllegalArgumentException("layoutAuthorityIdentity is required");
        return new Expected(name, authority, options.getKeyStrategy(), options.getPartitionCount(), options.getCopiesPerPartition());
    }

    private PartitionPlacement publishInitial(Expected expected, CacheConfig<?> config, PartitionKeyStrategy strategy) {
        CachePersistence persistence = persistence();
        if (!expected.authority().equals(persistence.identity)
                || !authority(expected.authority()).id().equals(caching.getContext().id()))
            throw new IllegalStateException("Only the configured authority may publish the partition placement");
        caching.claimPartitionName(expected.name());
        try { return publishClaimed(expected, config, strategy, persistence); }
        finally { caching.releasePartitionName(expected.name()); }
    }

    private PartitionPlacement publishClaimed(Expected expected, CacheConfig<?> config, PartitionKeyStrategy strategy,
            CachePersistence persistence) {
        try (var journal = persistence.openPartitionPlacement(expected.name(), caching.getContext().getAppRookConfig().getCacheJournalMaxBytes(), false)) {
            if (journal != null) {
                var current = progress(expected.name(), persistence.identity, journal);
                if (current != null) return expected.validate(current.placement());
            }
        }
        if ((long) expected.partitions() * expected.copies() > MAX_PLACEMENT_BYTES / 4)
            throw new IllegalArgumentException("Partition placement exceeds the metadata size limit");
        PartitionLayout layout = caching.planPartitions(config, strategy);
        var placement = new PartitionPlacement(expected.name(), persistence.identity, INITIAL_VERSION, expected.strategy(),
                IntStream.range(0, layout.partitionCount()).mapToObj(layout::owners).toList());
        String json = Json.encode(placement);
        if (json.getBytes(StandardCharsets.UTF_8).length > MAX_PLACEMENT_BYTES)
            throw new IllegalArgumentException("Partition placement exceeds the metadata size limit");
        if (closed) throw new IllegalStateException("Partition placements are closed");
        long maxBytes = caching.getContext().getAppRookConfig().getCacheJournalMaxBytes();
        var mutation = new CacheDurableStore.Mutation(PLACEMENT_KEY, json, null, false, null, null);
        CacheDurableStore.checkInitialMutationCapacity(mutation, maxBytes);
        try (var journal = persistence.openPartitionPlacement(expected.name(), maxBytes, true)) {
            journal.mutate(mutation);
        }
        return placement;
    }

    private PartitionPlacement read(String name) {
        CachePersistence persistence = persistence();
        if (!authority(persistence.identity).id().equals(caching.getContext().id()))
            throw new IllegalStateException("The local node is not the partition placement authority");
        requireUnused(name);
        if (persistence.hasLegacyJournal(name))
            throw new IllegalStateException("Existing cache journal requires a data migration before partition placement");
        PartitionPlacement cached = recent.get(name);
        if (cached != null) return cached;
        try (var journal = persistence.openPartitionPlacement(name, caching.getContext().getAppRookConfig().getCacheJournalMaxBytes(), false)) {
            Progress state = journal == null ? null : progress(name, persistence.identity, journal);
            if (state == null) throw new IllegalStateException("No committed partition placement for " + name);
            PartitionPlacement placement = state.placement();
            if (recent.size() == 8) recent.pollFirstEntry();
            recent.put(name, placement);
            return placement;
        }
    }

    private static Progress progress(String name, String identity, CacheDurableStore journal) {
        Object value = journal.state().data.get(PLACEMENT_KEY);
        if (value == null) return null;
        var placement = Json.decodeValue((String) value, PartitionPlacement.class);
        if (placement == null || !name.equals(placement.cacheName()) || !identity.equals(placement.authorityIdentity())
                || placement.version() != INITIAL_VERSION)
            throw new IllegalStateException("Invalid partition placement in the local journal");
        Object transfer = journal.state().data.get(TRANSFER_KEY);
        Progress current = transfer == null ? new Progress(placement, null, null)
                : Json.decodeValue((String) transfer, Progress.class);
        if (current == null || current.placement() == null || !name.equals(current.placement().cacheName())
                || !identity.equals(current.placement().authorityIdentity()))
            throw new IllegalStateException("Invalid partition transfer in the local journal");
        journal.confirmDurability();
        return current;
    }

    Future<PartitionPlacement> transfer(CacheConfig<?> config, int partition, long term, String target) {
        try {
            Expected expected = expectation(config);
            PartitionPlacement.requireText(target, "target store identity");
            if (partition < 0 || partition >= expected.partitions() || term < 1 || term == Long.MAX_VALUE)
                throw new IllegalArgumentException("Invalid partition or primary term");
            if (!expected.authority().equals(caching.getContext().getCacheReplicationIdentity()))
                throw new IllegalStateException("Primary transfer must be requested on the layout authority");
            if (!activeTransfers.add(expected.name()))
                throw new IllegalStateException("A primary transfer is running for this cache");

            Promise<PartitionPlacement> result = Promise.promise();
            then(onWorker(() -> begin(expected, partition, term, target)), previous -> continueTransfer(expected, previous))
                    .onComplete(done -> {
                        activeTransfers.remove(expected.name());
                        if (done.failed()) result.tryFail(done.cause());
                        else result.tryComplete(done.result());
                    });
            return result.future();
        } catch (Exception error) { return Future.failedFuture(error); }
    }

    private Progress begin(Expected expected, int partition, long term, String target) {
        return update(expected, previous -> {
            PartitionPlacement placement = previous.placement();
            String primary = placement.partitions().get(partition).getFirst();
            long currentTerm = placement.primaryTerms().get(partition);
            if (previous.transfer() != null) {
                Transfer pendingTransfer = previous.transfer();
                if (pendingTransfer.scope().partition() == partition && pendingTransfer.term() == term
                        && pendingTransfer.target().equals(target)) return previous;
                throw new IllegalStateException("A different primary transfer is pending recovery");
            }
            if (currentTerm == term + 1 && primary.equals(target)) return previous; // completed request retried
            if (currentTerm != term) throw new IllegalStateException("Obsolete partition primary term");
            // Validate the successor before persisting the intent or freezing the primary.
            checkPlacementSize(placement.withPrimary(partition, target));
            var scope = new PartitionPrimaryJournal.Scope(expected.name(), expected.authority(), partition);
            return new Progress(placement, new Transfer(scope, term, primary, target), null);
        });
    }

    private Future<PartitionPlacement> continueTransfer(Expected expected, Progress previous) {
        Transfer transfer = previous.transfer();
        if (transfer == null) return Future.succeededFuture(previous.placement());
        if (previous.fence() != null) return install(expected, previous);
        var owners = previous.placement().partitions().get(transfer.scope().partition());
        return then(send(transfer.source(), new Command(transfer, Step.FREEZE, 0)), sequence ->
                then(acknowledgeAll(owners, transfer.source(), new Command(transfer, Step.PREPARE, sequence)), ignored ->
                    then(onWorker(() -> update(expected, current -> {
                        if (!current.equals(previous)) throw new IllegalStateException("Partition transfer changed");
                        return new Progress(current.placement().withPrimary(transfer.scope().partition(), transfer.target()),
                                transfer, sequence);
                    })), committed -> install(expected, committed))));
    }

    private Future<PartitionPlacement> install(Expected expected, Progress committed) {
        Transfer transfer = committed.transfer();
        var command = new Command(transfer, Step.INSTALL, committed.fence());
        var owners = committed.placement().partitions().get(transfer.scope().partition());
        // Install on replicas before the successor can accept a write in the new term.
        return then(acknowledgeAll(owners, transfer.target(), command), ignored ->
                then(send(transfer.target(), command), sequence -> onWorker(() -> {
                    if (sequence != command.sequence()) throw new IllegalStateException("Invalid primary install receipt");
                    return update(expected, current -> {
                        if (!current.equals(committed)) throw new IllegalStateException("Partition transfer changed");
                        return new Progress(current.placement(), null, null);
                    }).placement();
                })));
    }

    private Future<Void> acknowledgeAll(List<String> owners, String except, Command command) {
        Future<Void> all = Future.succeededFuture();
        for (String owner : owners) {
            if (!owner.equals(except))
                all = then(all, ignored -> then(send(owner, command), sequence -> sequence == command.sequence()
                        ? Future.succeededFuture() : Future.failedFuture("Invalid partition transfer receipt")));
        }
        return all;
    }

    private Progress update(Expected expected, UnaryOperator<Progress> change) {
        CachePersistence persistence = persistence();
        if (!persistence.identity.equals(expected.authority())
                || !authority(expected.authority()).id().equals(caching.getContext().id()))
            throw new IllegalStateException("Only the configured authority may change partition placement");
        requireUnused(expected.name());
        if (persistence.hasLegacyJournal(expected.name()))
            throw new IllegalStateException("Existing cache journal requires migration");
        long max = caching.getContext().getAppRookConfig().getCacheJournalMaxBytes();
        try (var journal = persistence.openPartitionPlacement(expected.name(), max, false)) {
            Progress current = journal == null ? null : progress(expected.name(), expected.authority(), journal);
            expected.validate(current == null ? null : current.placement());
            Progress next = change.apply(current);
            if (!next.equals(current)) {
                if (current.transfer() == null && next.transfer() != null) {
                    Transfer transfer = next.transfer();
                    var updated = next.placement().withPrimary(transfer.scope().partition(), transfer.target());
                    // Reserve capacity for the largest possible committed frontier before contacting the source.
                    journal.checkMutationFitsCheckpoint(transferMutation(new Progress(updated, transfer, Long.MAX_VALUE)));
                }
                recent.remove(expected.name());
                journal.mutate(transferMutation(next));
            }
            return next;
        }
    }

    private static CacheDurableStore.Mutation transferMutation(Progress progress) {
        return new CacheDurableStore.Mutation(TRANSFER_KEY, Json.encode(progress), null, false, null, null);
    }

    private Future<Long> send(String identity, Command command) {
        try {
            if (closed) return Future.failedFuture("Partition placements are closed");
            ClusterNode peer = authority(identity);
            if (peer.id().equals(caching.getContext().id())) return onWorker(() -> apply(command));
            return request(identity, TcpMessageCode.TCP_COM_PARTITION_TRANSFER, TcpMessageCode.TCP_COM_PARTITION_TRANSFER_REPLY,
                    command, MAX_TRANSFER_BYTES, 32, Long.class);
        } catch (Exception error) { return Future.failedFuture(error); }
    }

    <T> Future<T> request(String identity, int code, int replyCode, Object command, int maxRequest, int maxReply, Class<T> replyType) {
        try {
            ClusterNode peer = authority(identity);
            Buffer payload = Json.encodeToBuffer(command);
            Promise<T> result = Promise.promise();
            try {
                if (payload.length() > maxRequest) throw new IllegalArgumentException("Partition request is too large");
                var request = new TCPMessage(payload).setCode(code);
                synchronized (lifecycle) {
                    if (closed) return Future.failedFuture("Partition placements are closed");
                    pending.add(result);
                }
                result.onComplete(ignored -> { synchronized (lifecycle) { pending.remove(result); } });
                caching.getCluster().getCommunicationSpi().send(peer, request, reply -> {
                    if (reply.failed()) { result.tryFail(reply.cause()); return; }
                    if (!reply.succeeded()) return;
                    try {
                        if (reply.getCode() != replyCode || !peer.id().equals(reply.getNodeId())
                                || authority(identity) != peer || reply.payloadLength() == 0 || reply.payloadLength() > maxReply)
                            throw new IllegalStateException("Invalid partition reply");
                        onWorker(() -> {
                            if (authority(identity) != peer) throw new IllegalStateException("Obsolete partition peer");
                            Buffer body = reply.getPayload();
                            try {
                                T response = Json.decodeValue(body, replyType);
                                if (response == null) throw new IllegalStateException("Empty partition response");
                                return response;
                            } finally { body.release(); }
                        }).onComplete(decoded -> {
                            if (decoded.failed()) result.tryFail(decoded.cause());
                            else result.tryComplete(decoded.result());
                        });
                    } catch (Exception error) { result.tryFail(error); }
                });
            } catch (Exception error) { result.tryFail(error); }
            finally { payload.release(); }
            return result.future();
        } catch (Exception error) { return Future.failedFuture(error); }
    }

    Future<Buffer> receiveTransfer(AbstractInteractMessage message) {
        if (message.payloadLength() == 0 || message.payloadLength() > MAX_TRANSFER_BYTES)
            return Future.failedFuture("Invalid partition transfer command");
        return onWorker(() -> {
            if (!caching.getCluster().getCommunicationSpi().isCurrentClusterSender(message))
                throw new IllegalStateException("Obsolete partition transfer connection");
            Buffer body = message.getPayload();
            try {
                Command command = Json.decodeValue(body, Command.class);
                if (!authority(command.transfer().scope().layoutAuthority()).id().equals(message.getNodeId()))
                    throw new IllegalStateException("Partition transfer sender is not the pinned authority");
                return Json.encodeToBuffer(apply(command));
            } finally { body.release(); }
        });
    }

    private long apply(Command command) {
        Transfer transfer = command.transfer();
        PartitionPrimaryJournal.Scope scope = transfer.scope();
        checkedName(scope.cacheName());
        requireUnused(scope.cacheName());
        if (scope.partition() < 0 || transfer.term() < 1 || command.sequence() < 0)
            throw new IllegalArgumentException("Invalid partition transfer command");
        CachePersistence persistence = persistence();
        PartitionPrimaryJournal shard = recoverLocal(scope);
        return switch (command.step()) {
            case FREEZE -> {
                if (!persistence.identity.equals(transfer.source()))
                    throw new IllegalStateException("Partition fence must come from the current primary");
                yield shard.freeze(transfer.term(), transfer.target()).sequence();
            }
            case PREPARE -> {
                shard.prepare(transfer.source(), transfer.term(), transfer.target(), command.sequence());
                yield command.sequence();
            }
            case INSTALL -> {
                shard.install(transfer.source(), transfer.term(), transfer.target(), command.sequence());
                yield command.sequence();
            }
        };
    }

    PartitionPrimaryJournal recoverLocal(PartitionPrimaryJournal.Scope scope) {
        checkedName(scope.cacheName());
        PartitionPlacement.requireText(scope.layoutAuthority(), "layout authority");
        if (scope.partition() < 0) throw new IllegalArgumentException("Invalid partition");
        requireUnused(scope.cacheName());
        CachePersistence persistence = persistence();
        return localPartitions.computeIfAbsent(scope, ignored -> {
            var journal = persistence.openPartition(scope, caching.getContext().getAppRookConfig().getCacheJournalMaxBytes(), false);
            if (journal == null) throw new IllegalStateException("Partition shard is not provisioned on this store");
            return new PartitionPrimaryJournal(journal, persistence.identity, scope);
        });
    }

    private static void checkPlacementSize(PartitionPlacement placement) {
        if (Json.encode(placement).getBytes(StandardCharsets.UTF_8).length > MAX_PLACEMENT_BYTES)
            throw new IllegalArgumentException("Partition placement exceeds the metadata size limit");
    }

    static <T, U> Future<U> then(Future<T> first, Function<T, Future<U>> next) {
        Promise<U> result = Promise.promise();
        first.onComplete(previous -> {
            if (previous.failed()) { result.tryFail(previous.cause()); return; }
            try {
                next.apply(previous.result()).onComplete(done -> {
                    if (done.failed()) result.tryFail(done.cause());
                    else result.tryComplete(done.result());
                });
            } catch (Exception error) { result.tryFail(error); }
        });
        return result.future();
    }

    private CachePersistence persistence() {
        if (closed) throw new IllegalStateException("Partition placements are closed");
        return caching.partitionPlacementPersistence();
    }

    private void requireUnused(String name) {
        if (caching.getCache(name) != null)
            throw new IllegalStateException("Existing cache requires a data migration before partition placement");
    }

    private static String checkedName(String name) {
        if (PartitionPlacement.requireText(name, "cacheName").getBytes(StandardCharsets.UTF_8).length > MAX_NAME_BYTES)
            throw new IllegalArgumentException("Cache name is too long");
        return name;
    }

    <T> Future<T> onWorker(Callable<T> operation) {
        Promise<T> result = Promise.promise();
        synchronized (lifecycle) {
            if (closed) return Future.failedFuture("Partition placements are closed");
            pending.add(result);
            try { worker.execute(() -> execute(operation, result)); }
            catch (java.util.concurrent.RejectedExecutionException full) {
                pending.remove(result);
                return Future.failedFuture(full);
            }
        }
        return result.future();
    }

    private <T> void execute(Callable<T> operation, Promise<T> result) {
        synchronized (lifecycle) {
            if (closed) return; // closeAsync owns completion of cancelled work.
            executing = true;
        }
        T value = null;
        Exception failure = null;
        try { value = operation.call(); }
        catch (Exception error) { failure = error; }
        boolean deliver;
        synchronized (lifecycle) {
            executing = false;
            deliver = pending.remove(result);
        }
        if (!deliver) {
            if (value instanceof Buffer buffer) buffer.release();
        } else if (failure != null) result.tryFail(failure);
        else result.tryComplete(value);
    }

    Future<Void> prepareStore(CacheConfig<?> config, int partition) {
        return then(openPartition(config, partition), ignored -> Future.succeededFuture());
    }

    /** Opens a store's shard only from the placement resolved through its pinned authority. */
    Future<PartitionPrimaryJournal> openPartition(CacheConfig<?> config, int partition) {
        Promise<PartitionPrimaryJournal> result = Promise.promise();
        resolve(config).onComplete(resolved -> {
            if (resolved.failed()) result.tryFail(resolved.cause());
            else onWorker(() -> openLocal(resolved.result(), partition)).onComplete(opened -> {
                if (opened.failed()) result.tryFail(opened.cause());
                else result.tryComplete(opened.result());
            });
        });
        return result.future();
    }

    private PartitionPrimaryJournal openLocal(PartitionPlacement placement, int partition) {
        CachePersistence persistence = persistence();
        if (!placement.partitions().get(partition).contains(persistence.identity))
            throw new IllegalStateException("This store does not own the partition");
        var scope = new PartitionPrimaryJournal.Scope(placement.cacheName(), placement.authorityIdentity(), partition);
        caching.claimPartitionName(placement.cacheName());
        try {
            PartitionPrimaryJournal shard = localPartitions.computeIfAbsent(scope, ignored -> {
                long maxBytes = caching.getContext().getAppRookConfig().getCacheJournalMaxBytes();
                var journal = persistence.openPartition(scope, maxBytes, placement.primaryTerms().get(partition) == INITIAL_VERSION);
                if (journal == null) throw new IllegalStateException("Partition shard must be restored before it can be opened");
                return new PartitionPrimaryJournal(journal, persistence.identity, placement, partition);
            });
            shard.prepareRouting(placement.partitions().size(), placement.keyStrategy());
            return shard;
        } finally { caching.releasePartitionName(placement.cacheName()); }
    }

    /** Stops admission immediately. The final worker task owns WAL cleanup after any active operation. */
    Future<Void> closeAsync() {
        List<Promise<?>> cancelled;
        boolean defer;
        synchronized (lifecycle) {
            if (closed) return stopped.future();
            closed = true;
            cancelled = List.copyOf(pending);
            pending.clear();
            worker.getQueue().clear();
            defer = executing || !localPartitions.isEmpty();
            if (defer) worker.execute(this::closeJournals);
            worker.shutdown();
        }
        for (Promise<?> request : cancelled) request.tryFail("Partition placements are closed");
        if (!defer) closeJournals();
        return stopped.future();
    }

    private void closeJournals() {
        recent.clear();
        IllegalStateException failure = null;
        for (PartitionPrimaryJournal partition : localPartitions.values()) {
            try { partition.close(); }
            catch (RuntimeException error) {
                if (failure == null) failure = new IllegalStateException("Cannot close partition journals");
                failure.addSuppressed(error);
            }
        }
        localPartitions.clear();
        if (failure != null) stopped.tryFail(failure);
        else stopped.tryComplete();
    }
}
