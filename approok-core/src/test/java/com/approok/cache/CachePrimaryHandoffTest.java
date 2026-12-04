package com.approok.cache;

import com.approok.cache.query.expr.CacheQuery;
import com.approok.core.type.TcpMessageCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class CachePrimaryHandoffTest {
    @TempDir Path root;
    private void backlog(FailoverHarness mesh) {
        var source = mesh.nodes.get("primary");
        source.cache.put("k", "first"); source.cache.remove(CacheQuery.all()); source.cache.put("k", "last"); mesh.drain();
    }

    @Test void transferPersistsBeforeSourceRetiresAndNewWritesFollowOldTargetFifo() {
        try (var mesh = new FailoverHarness(root)) {
            var old = mesh.add("primary"); var next = mesh.add("backup"); var replica = mesh.add("replica");
            mesh.offline("replica"); backlog(mesh); assertEquals(3, old.cache.getRemoteQueue().size());
            var original = old.cache.getRemoteQueue().values().iterator().next();
            mesh.promote("backup"); assertTrue(next.cache.put("new", "too-early").failed());
            mesh.drain(); assertTrue(old.cache.getRemoteQueue().isEmpty()); assertEquals(3, next.cache.getRemoteQueue().size());
            assertTrue(original.isHandedOff()); assertFalse(original.isDelivered());
            assertTrue(next.cache.primaryHandoff.state.ready);
            next.cache.put("k", "new-owner"); mesh.drain();
            assertEquals(4, next.cache.getRemoteQueue().size());
            List<Object> observed = new ArrayList<>(); replica.cache.addEntryUpdateListeners((event, key, before, after) -> observed.add(after));
            mesh.online("replica"); mesh.drain();
            assertEquals(List.of("first", "last", "new-owner"), observed);
            assertEquals(Map.of("k", "new-owner"), replica.cache.store()); assertTrue(next.cache.getRemoteQueue().isEmpty());
            assertTrue(next.cache.primaryHandoff.state.cleanup.isEmpty());
        }
    }

    @Test void newPrimaryDrainsItsOwnMissingOperationsBeforeAdmittingWrites() {
        try (var mesh = new FailoverHarness(root)) {
            var old = mesh.add("primary"); var next = mesh.add("backup"); mesh.add("replica");
            mesh.offline("backup"); backlog(mesh); assertTrue(next.cache.store().isEmpty());
            mesh.promote("backup"); mesh.online("backup");
            assertTrue(next.cache.put("new", "rejected").failed()); mesh.drain();
            assertEquals("last", next.cache.store().get("k")); assertTrue(next.cache.primaryHandoff.state.ready);
            next.cache.put("k", "after"); mesh.drain();
            assertEquals("after", next.cache.store().get("k")); assertTrue(old.cache.getRemoteQueue().isEmpty());
        }
    }

    @Test void alreadyAppliedOperationWithLostAckIsNotAppliedAgainOnPromotion() {
        try (var mesh = new FailoverHarness(root)) {
            var old = mesh.add("primary"); var next = mesh.add("backup");
            AtomicInteger applied = new AtomicInteger(); next.cache.addEntryUpdateListeners((event, key, before, after) -> applied.incrementAndGet());
            mesh.drop = delivery -> delivery.source() == old && delivery.sent().message().getCode() == TcpMessageCode.TCP_COM_CACHE_PUT;
            old.cache.put("k", "once"); mesh.drain(); assertEquals(1, applied.get()); assertEquals(1, old.cache.getRemoteQueue().size());
            mesh.drop = delivery -> false; mesh.promote("backup"); mesh.drain();
            assertEquals(1, applied.get()); assertEquals("once", next.cache.store().get("k"));
            assertTrue(old.cache.getRemoteQueue().isEmpty()); assertTrue(next.cache.getRemoteQueue().isEmpty());
        }
    }

    @Test void lostFetchAndCommitRepliesRetryWithoutDuplicatingImportedEntries() {
        try (var mesh = new FailoverHarness(root)) {
            var old = mesh.add("primary"); var next = mesh.add("backup"); mesh.add("replica");
            mesh.offline("replica"); backlog(mesh);
            AtomicInteger droppedFetch = new AtomicInteger(), droppedCommit = new AtomicInteger();
            mesh.drop = delivery -> {
                if (delivery.sent().message().getValue() instanceof CachePrimaryHandoff.Request request) {
                    if (request.source() == null) return false;
                    if (request.commit() == null && droppedFetch.getAndIncrement() == 0) return true;
                    if (request.commit() != null && droppedCommit.getAndIncrement() == 0) return true;
                }
                return false;
            };
            mesh.promote("backup"); mesh.drain(); assertEquals(3, old.cache.getRemoteQueue().size());
            next.nextTimer(); next.nextTimer(); mesh.drain();
            assertEquals(3, next.cache.getRemoteQueue().size()); assertTrue(old.cache.getRemoteQueue().isEmpty());
            assertFalse(next.cache.primaryHandoff.state.cleanup.isEmpty());
            next.nextTimer(); next.nextTimer(); mesh.drain();
            assertEquals(3, next.cache.getRemoteQueue().size()); assertTrue(next.cache.primaryHandoff.state.cleanup.isEmpty());
            mesh.online("replica"); mesh.drain(); assertTrue(next.cache.getRemoteQueue().isEmpty());
        }
    }

    @Test void failoverAgainBeforeFirstHandoffCompletesRecoversTheDependencyChain() {
        try (var mesh = new FailoverHarness(root)) {
            var old = mesh.add("primary"); mesh.add("backup"); var third = mesh.add("third"); var replica = mesh.add("replica");
            mesh.offline("replica"); backlog(mesh);
            mesh.offline("primary"); mesh.promote("backup", "primary"); mesh.drain();
            assertFalse(mesh.nodes.get("backup").cache.primaryHandoff.state.ready);
            mesh.promote("third", "primary"); mesh.drain(); assertFalse(third.cache.primaryHandoff.state.ready);
            assertTrue(third.cache.put("new", "rejected").failed());
            mesh.online("primary"); mesh.drain();
            assertTrue(third.cache.primaryHandoff.state.ready); assertTrue(old.cache.getRemoteQueue().isEmpty());
            third.cache.put("k", "third-owner"); mesh.drain(); mesh.online("replica"); mesh.drain();
            assertEquals("third-owner", replica.cache.store().get("k")); assertTrue(third.cache.getRemoteQueue().isEmpty());
        }
    }

    @Test void returningToTheSameNodeStillRejectsPacketsFromItsEarlierTerm() {
        try (var mesh = new FailoverHarness(root)) {
            var old = mesh.add("primary"); mesh.add("backup"); var replica = mesh.add("replica");
            old.cache.put("k", "old"); mesh.drain();
            CacheMessage<?> delayed = old.sent.stream().filter(sent -> sent.node().id().equals("replica")
                    && sent.message().getCode() == TcpMessageCode.TCP_COM_CACHE_PUT).findFirst().orElseThrow().message().copy();
            mesh.promote("backup"); mesh.drain(); mesh.promote("primary"); mesh.drain();
            old.cache.put("k", "current"); mesh.drain();
            assertEquals(2, old.cache.primaryHandoff.state.term);
            assertThrows(IllegalStateException.class, () -> replica.cache.applyReplication(delayed));
            assertEquals("current", replica.cache.store().get("k"));
        }
    }

    @Test void transferCapacityFailureLeavesSourceIntactAndAutomaticallyRetriesAfterCorrection() {
        try (var mesh = new FailoverHarness(root)) {
            var old = mesh.add("primary"); var next = mesh.add("backup"); mesh.add("replica");
            mesh.offline("replica"); backlog(mesh); next.cache.getConfig().getReplication().setMaxPendingEntries(1);
            mesh.promote("backup"); mesh.drain();
            assertEquals(3, old.cache.getRemoteQueue().size()); assertTrue(next.cache.getRemoteQueue().isEmpty());
            assertFalse(next.cache.primaryHandoff.state.ready);
            next.cache.getConfig().getReplication().setMaxPendingEntries(10_000); next.nextTimer(); mesh.drain();
            assertTrue(old.cache.getRemoteQueue().isEmpty()); assertEquals(3, next.cache.getRemoteQueue().size());
        }
    }

    @Test void topologyElectionWrapsAfterTheLastNodeAndStartsHandoffAutomatically() {
        try (var mesh = new FailoverHarness(root)) {
            var old = mesh.add("primary"); var next = mesh.add("backup"); var replica = mesh.add("replica");
            old.context.setJoinTime(30); next.context.setJoinTime(10); replica.context.setJoinTime(20);
            next.cluster.getNodes().get("primary").setJoinTime(30); next.cluster.getNodes().get("replica").setJoinTime(20);
            mesh.offline("replica"); backlog(mesh);
            var left = next.cluster.getNodes().remove("primary");
            next.caching.getTopologyChangeHandler().topologyChanged(com.approok.core.type.TopologyChangeEventType.NODE_LEFT, left);
            assertEquals("backup", next.cache.getPrimaryNodeId()); assertFalse(next.cache.primaryHandoff.state.ready);
            mesh.refresh(); mesh.drain();
            assertTrue(next.cache.primaryHandoff.state.ready); assertTrue(old.cache.getRemoteQueue().isEmpty());
            mesh.online("replica"); mesh.drain(); assertEquals("last", replica.cache.store().get("k"));
        }
    }

    @Test void restartedFormerPrimaryIsResolvedByPersistentIdentityAndRetiresItsOriginalExport() {
        try (var mesh = new FailoverHarness(root)) {
            var old = mesh.add("primary"); var next = mesh.add("backup"); var replica = mesh.add("replica");
            String identity = old.context.getCacheReplicationIdentity();
            mesh.offline("replica"); backlog(mesh); mesh.promote("backup");
            mesh.remove("primary"); mesh.drain(); assertFalse(next.cache.primaryHandoff.state.ready);
            var restarted = mesh.add("primary-restarted", "primary");
            assertEquals(identity, restarted.context.getCacheReplicationIdentity()); mesh.drain();
            assertTrue(next.cache.primaryHandoff.state.ready); assertTrue(restarted.cache.getRemoteQueue().isEmpty());
            mesh.online("replica"); mesh.drain(); assertEquals("last", replica.cache.store().get("k"));
        }
    }

    @Test void obsoleteAnnouncementsAndUnversionedNetworkChangesCannotResurrectAnOldPrimary() {
        try (var mesh = new FailoverHarness(root)) {
            var old = mesh.add("primary"); var next = mesh.add("backup");
            var stale = old.cache.primaryHandoff.announcement(); mesh.promote("backup"); mesh.drain();
            assertThrows(IllegalStateException.class, () -> next.cache.primaryHandoff.accept(stale));
            CacheMessage<Object> legacy = new CacheMessage<>(); legacy.setCacheName("data"); legacy.setPrimaryNodeId("primary");
            List<com.approok.core.async.AsyncResult<Void>> replies = new ArrayList<>();
            next.caching.getCacheMessageHandler().setPrimaryNodeId(legacy, replies::add);
            assertTrue(replies.getFirst().failed()); assertEquals("backup", next.cache.getPrimaryNodeId());
            assertEquals(1, next.cache.primaryHandoff.state.term);
        }
    }

    @Test void missingSourceUsesTopologyEventsWithoutOfflinePollingTimers() {
        try (var mesh = new FailoverHarness(root)) {
            mesh.add("primary"); var next = mesh.add("backup");
            mesh.offline("primary"); mesh.promote("backup", "primary"); mesh.drain();
            assertTrue(next.timers.isEmpty()); assertTrue(next.cache.put("k", "rejected").failed());
            mesh.online("primary"); mesh.drain(); assertTrue(next.cache.primaryHandoff.state.ready);
        }
    }

    @Test void primaryFenceIsReusedUntilTheTargetConnectionChanges() {
        try (var mesh = new FailoverHarness(root)) {
            mesh.add("primary"); var next = mesh.add("backup"); mesh.add("replica"); mesh.promote("backup"); mesh.drain();
            for (int i = 0; i < 10; i++) { next.cache.put("k", "value-" + i); mesh.drain(); }
            java.util.function.Predicate<FailoverHarness.Delivery> fence = delivery -> delivery.source() == next
                    && delivery.target().context.id().equals("replica")
                    && delivery.sent().message().getValue() instanceof CachePrimaryHandoff.Request request && request.source() == null;
            assertEquals(1, mesh.deliveries.stream().filter(fence).count());
            var connection = next.cluster.getNodes().get("replica"); connection.setComSocket(next.socket()); next.ready(connection);
            next.cache.put("k", "new-connection"); mesh.drain();
            assertEquals(2, mesh.deliveries.stream().filter(fence).count());
        }
    }

    @Test void concurrentCacheFailoversShareABoundedControlRequestBudget() {
        try (var mesh = new FailoverHarness(root)) {
            var old = mesh.add("primary"); var next = mesh.add("backup");
            List<Cache<Object>> promoted = new ArrayList<>();
            for (int i = 0; i < 48; i++) {
                old.cache("c" + i); var cache = next.cache("c" + i); cache.setPrimaryNodeId("backup"); promoted.add(cache);
            }
            next.run();
            assertEquals(16, next.sent.stream().filter(sent -> sent.message().getCode() == TcpMessageCode.TCP_COM_CACHE_HANDOFF).count());
            AtomicInteger peak = new AtomicInteger(); mesh.before = delivery -> peak.accumulateAndGet(next.timers.size(), Math::max);
            mesh.drain(); assertTrue(peak.get() <= 16); assertTrue(next.timers.isEmpty());
            assertTrue(promoted.stream().allMatch(cache -> cache.primaryHandoff.state.ready && cache.primaryHandoff.state.cleanup.isEmpty()));
        }
    }

    @Test void legacyOutboxWithoutLeadershipIsRecoveredBeforeAcceptingNewPrimaryMetadata() {
        try (var mesh = new FailoverHarness(root)) {
            var old = mesh.add("primary"); var next = mesh.add("backup"); var replica = mesh.add("replica");
            var promoted = next.cache("legacy"); promoted.putLocal("k", "legacy-value"); replica.cache("legacy");
            promoted.setPrimaryNodeId("backup");
            Path journal = root.resolve("primary").resolve(CachePersistence.fileName("null:durable-node"))
                    .resolve(CachePersistence.fileName("legacy") + ".wal");
            try (var legacy = new CacheDurableStore(journal, 256L * 1024 * 1024)) {
                CacheMessage<Object> message = new CacheMessage<>(); message.setCacheName("legacy"); message.setPrimaryNodeId("primary");
                message.setKey("k"); message.setValue("legacy-value"); message.setCode(TcpMessageCode.TCP_COM_CACHE_PUT);
                var entry = new CacheRemoteQueueEntry("replica", message); entry.sequence = 1; entry.index = 1;
                entry.targetIdentity = replica.context.getCacheReplicationIdentity(); legacy.enqueue(List.of(entry));
                legacy.mutate(new CacheDurableStore.Mutation("k", "legacy-value", null, false, null, null));
            }
            Cache<Object> recovered = new Cache<>(old.cluster, old.context); recovered.config = new CacheConfig<>("legacy");
            recovered.setName("legacy"); recovered.setPrimaryNodeId("backup"); recovered.initialLeadership = promoted.leadershipMetadata();
            old.caching.addCache(recovered); mesh.drain();
            assertTrue(recovered.getRemoteQueue().isEmpty()); assertTrue(promoted.isPrimaryReady());
            assertEquals("legacy-value", replica.caching.<Object>getCache("legacy").store().get("k"));
        }
    }
}
