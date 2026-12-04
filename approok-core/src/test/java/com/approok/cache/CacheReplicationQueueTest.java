package com.approok.cache;

import com.approok.cache.query.expr.CacheQuery;
import com.approok.core.async.*;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.JsonObject;
import com.approok.core.message.TCPMessage;
import com.approok.core.type.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class CacheReplicationQueueTest {
    @Test void reconnectDeliversPutRemovePutInOrderAndRemovesOnlyAcknowledgedEntries() {
        try (ReplicationFixture f = new ReplicationFixture(); ReplicationFixture receiver = new ReplicationFixture("replica", 64)) {
            ClusterNode node = f.node("replica", false);
            assertTrue(f.cache.put("key", "before").succeeded());
            assertTrue(f.cache.remove(CacheQuery.all()).succeeded());
            assertTrue(f.cache.put("key", "after").succeeded());
            assertEquals(3, f.cache.getRemoteQueue().size()); assertTrue(f.timers.isEmpty());
            f.ready(node); assertEquals(1, f.sent.size());
            assertEquals("before", f.sent.getFirst().message().getValue());
            assertTrue(f.apply(0, receiver).succeeded()); f.ack(0);
            assertEquals(2, f.cache.getRemoteQueue().size()); assertEquals(2, f.sent.size());
            assertEquals(TcpMessageCode.TCP_COM_CACHE_REMOVE, f.sent.get(1).message().getCode());
            assertNotNull(f.sent.get(1).message().getQuery());
            assertTrue(f.apply(1, receiver).succeeded()); f.ack(1, List.of("key"));
            assertEquals(1, f.cache.getRemoteQueue().size()); assertEquals(3, f.sent.size());
            assertTrue(f.apply(2, receiver).succeeded()); f.ack(2);
            assertEquals("after", receiver.cache.get("key"));
            assertTrue(f.cache.getRemoteQueue().isEmpty()); assertTrue(f.timers.isEmpty());
        }
    }

    @Test void duplicateReconnectDoesNotBypassBackoffOrCreateParallelAttempts() {
        try (ReplicationFixture f = new ReplicationFixture()) {
            ClusterNode node = f.node("replica", false); f.cache.put("key", "value"); f.ready(node);
            for (int i = 0; i < 30; i++) f.ready(node);
            assertEquals(1, f.sent.size());
            Throwable error = new IllegalStateException("temporary failure"); f.fail(0, error);
            CacheRemoteQueueEntry entry = f.cache.getRemoteQueue().values().iterator().next();
            assertSame(error, entry.getLastFailure()); assertEquals(1, entry.getAttempts());
            for (int i = 0; i < 30; i++) f.ready(node);
            assertEquals(1, f.sent.size()); assertEquals(1, f.timers.size());
            f.nextTimer(); assertEquals(2, f.sent.size());
            assertNotEquals(f.sent.get(0).message().getId(), f.sent.get(1).message().getId());
            assertEquals(f.sent.get(0).message().getReplicationSequence(), f.sent.get(1).message().getReplicationSequence());
            assertEquals(f.sent.get(0).message().getReplicationStream(), f.sent.get(1).message().getReplicationStream());
            f.ack(0); assertEquals(1, f.cache.getRemoteQueue().size(), "Late ACK cannot claim the retry");
            f.ack(1); assertTrue(f.cache.getRemoteQueue().isEmpty());
        }
    }

    @Test void onlineFailureIsRetriedAndFutureWaitsForAcknowledgement() {
        try (ReplicationFixture f = new ReplicationFixture()) {
            f.node("replica", true); Future<Object> result = f.cache.put("key", "value"); f.run();
            assertFalse(result.isComplated());
            f.fail(0, new IllegalStateException("write failed"));
            assertFalse(result.isComplated()); assertEquals(1, f.cache.getRemoteQueue().size());
            f.nextTimer(); f.ack(1);
            assertTrue(result.succeeded()); assertTrue(f.cache.getRemoteQueue().isEmpty());
        }
    }

    @Test void retryExhaustionRetainsBlockedEntriesAndExplicitRetryResumesInOrder() {
        try (ReplicationFixture f = new ReplicationFixture()) {
            f.cache.getConfig().getReplication().setMaxAttempts(2);
            f.node("replica", true);
            Future<Object> first = f.cache.put("key", "first");
            Future<Object> second = f.cache.put("key", "second"); f.run();
            f.fail(0, new IllegalStateException("first failure")); f.nextTimer();
            Throwable terminal = new IllegalStateException("retry exhausted"); f.fail(1, terminal);
            assertTrue(first.failed()); assertTrue(second.failed());
            assertEquals(2, f.cache.getRemoteQueue().size());
            assertTrue(f.cache.getRemoteQueue().values().stream().allMatch(CacheRemoteQueueEntry::isBlocked));
            var diagnostics = CacheDiagnostics.sample(f.caching, f.cache.getName()).caches().getFirst();
            assertEquals(2, diagnostics.pendingEntries());
            assertEquals(2, diagnostics.blockedEntries());
            assertTrue(f.timers.isEmpty()); assertEquals(2, f.sent.size());
            assertTrue(f.cache.put("other", "rejected").failed()); assertEquals(2, f.cache.getRemoteQueue().size());
            f.caching.retryRemoteCacheQueue("replica"); f.run();
            assertEquals("first", f.sent.get(2).message().getValue()); f.ack(2);
            assertEquals("second", f.sent.get(3).message().getValue()); f.ack(3);
            assertTrue(f.cache.getRemoteQueue().isEmpty()); assertSame(terminal, first.cause());
        }
    }

    @Test void timeoutCancelsTransportAndLateReplyCannotRemoveRetry() {
        try (ReplicationFixture f = new ReplicationFixture()) {
            f.node("replica", true); Future<Object> result = f.cache.put("key", "value"); f.run();
            String oldId = f.sent.getFirst().message().getId();
            f.nextTimer(); assertTrue(f.cancelledRequests.contains(oldId));
            assertTrue(f.cache.getRemoteQueue().values().iterator().next().getLastFailure() instanceof java.util.concurrent.TimeoutException);
            f.nextTimer(); assertEquals(2, f.sent.size());
            f.ack(0); assertFalse(result.isComplated()); assertEquals(1, f.cache.getRemoteQueue().size());
            f.ack(1); assertTrue(result.succeeded());
        }
    }

    @Test void replacementConnectionRejectsOldAckAndRetryResolvesCurrentNode() {
        try (ReplicationFixture f = new ReplicationFixture()) {
            f.node("replica", true); Future<Object> result = f.cache.put("key", "value"); f.run();
            ClusterNode replacement = f.node("replica", true); replacement.setJoinTime(99);
            f.ready(replacement); f.ack(0);
            assertFalse(result.isComplated()); assertEquals(1, f.cache.getRemoteQueue().size());
            f.nextTimer(); assertSame(replacement, f.sent.get(1).node());
            assertSame(replacement.getComSocket(), f.sent.get(1).socket());
            f.ack(1); assertTrue(result.succeeded());
        }
    }

    @Test void nodeLeavingPausesRetriesAndReconnectResumesWithoutLosingRecords() {
        try (ReplicationFixture f = new ReplicationFixture()) {
            ClusterNode node = f.node("replica", true); Future<Object> result = f.cache.put("key", "value"); f.run();
            f.caching.getTopologyChangeHandler().topologyChanged(TopologyChangeEventType.NODE_LEFT, node); f.run();
            assertTrue(f.timers.isEmpty()); assertTrue(f.cancelledRequests.contains(f.sent.getFirst().message().getId()));
            f.ack(0); assertFalse(result.isComplated()); assertEquals(1, f.cache.getRemoteQueue().size());
            node.setComSocket(f.socket()); f.ready(node); assertEquals(2, f.sent.size());
            f.ack(1); assertTrue(result.succeeded());
        }
    }

    @Test void sharedConcurrencyBudgetAndSingleTimerApplyAcrossCachesAndNodes() {
        try (ReplicationFixture f = new ReplicationFixture("primary", 2)) {
            for (int i = 0; i < 5; i++) f.node("replica-" + i, true);
            Cache<Object> other = f.cache("other");
            Future<Object> one = f.cache.put("key", "value"), two = other.put("key", "value"); f.run();
            assertEquals(2, f.sent.size()); assertEquals(1, f.timers.size());
            for (int i = 0; i < 10; i++) { assertTrue(f.sent.size() <= i + 2); f.ack(i); assertTrue(f.timers.size() <= 1); }
            assertEquals(10, f.sent.size()); assertTrue(one.succeeded()); assertTrue(two.succeeded());
            assertTrue(f.cache.getRemoteQueue().isEmpty()); assertTrue(other.getRemoteQueue().isEmpty());
        }
    }

    @Test void capacityLimitsRejectNewRecordsWithoutDiscardingExistingOnes() {
        try (ReplicationFixture f = new ReplicationFixture()) {
            f.node("replica", false); f.cache.getConfig().getReplication().setMaxPendingEntries(2);
            assertTrue(f.cache.put("one", "one").succeeded()); assertTrue(f.cache.put("two", "two").succeeded());
            assertTrue(f.cache.put("three", "three").failed()); assertEquals(2, f.cache.getRemoteQueue().size());
            assertTrue(f.cache.getRemoteQueue().values().stream().noneMatch(CacheRemoteQueueEntry::isDelivered));
            Cache<Object> bytes = f.cache("bytes"); bytes.getConfig().getReplication().setMaxPendingBytes(10);
            assertTrue(bytes.put("key", "too big").failed()); assertTrue(bytes.getRemoteQueue().isEmpty());
        }
    }

    @Test void queuedValuesAndInspectionAreImmutableSnapshots() {
        try (ReplicationFixture f = new ReplicationFixture()) {
            ClusterNode node = f.node("replica", false);
            Map<String, String> value = new HashMap<>(); value.put("state", "original");
            f.cache.put("key", value); value.put("state", "mutated");
            var snapshot = f.cache.getRemoteQueue(); snapshot.values().iterator().next().getMessage().setValue(null);
            snapshot.clear(); assertEquals(1, f.cache.getRemoteQueue().size());
            f.ready(node); assertEquals(Map.of("state", "original"), f.sent.getFirst().message().getValue()); f.ack(0);
        }
    }

    @Test void synchronousSendExceptionKeepsRecordAndRetries() {
        try (ReplicationFixture f = new ReplicationFixture()) {
            f.node("replica", true); f.sendFailure = new IllegalStateException("write threw");
            Future<Object> result = f.cache.put("key", "value"); f.run();
            assertFalse(result.isComplated()); assertEquals(1, f.cache.getRemoteQueue().size());
            f.nextTimer(); f.ack(1); assertTrue(result.succeeded());
        }
    }

    @Test void disposalCancelsInflightRequestsTimersAndPendingFutures() throws Exception {
        try (ReplicationFixture f = new ReplicationFixture()) {
            f.node("replica", true); Future<Object> result = f.cache.put("key", "value"); f.run();
            f.caching.disposeCache("data"); f.run();
            assertTrue(result.failed()); assertTrue(f.timers.isEmpty()); assertTrue(f.cache.getRemoteQueue().isEmpty());
            assertTrue(f.cancelledRequests.contains(f.sent.getFirst().message().getId()));
            f.ack(0); assertTrue(result.failed()); assertEquals(1, f.sent.size());
        }
    }

    @Test void ownershipChangeBlocksOldPrimaryAndCannotBeBypassedByReconnect() {
        try (ReplicationFixture f = new ReplicationFixture()) {
            ClusterNode node = f.node("replica", true); Future<Object> result = f.cache.put("key", "value"); f.run();
            f.cache.setPrimaryNodeId("new-primary"); f.run();
            assertTrue(result.failed()); assertTrue(f.cache.getRemoteQueue().values().iterator().next().isBlocked());
            node.setComSocket(f.socket()); f.ready(node); f.caching.retryRemoteCacheQueue("replica"); f.run();
            f.ack(0); assertEquals(1, f.sent.size()); assertEquals(1, f.cache.getRemoteQueue().size());
        }
    }

    @Test void offlineNodesDoNotCreatePollingTimersAndOneReconnectTargetsOnlyThatNode() {
        try (ReplicationFixture f = new ReplicationFixture()) {
            for (int i = 0; i < 1000; i++) f.node("replica-" + i, false);
            assertTrue(f.cache.put("key", "value").succeeded()); f.run();
            assertEquals(1000, f.cache.getRemoteQueue().size()); assertTrue(f.sent.isEmpty()); assertTrue(f.timers.isEmpty());
            f.ready(f.cluster.getNodes().get("replica-42"));
            assertEquals(1, f.sent.size()); assertEquals("replica-42", f.sent.getFirst().node().id());
            f.ack(0); assertEquals(999, f.cache.getRemoteQueue().size()); assertTrue(f.timers.isEmpty());
        }
    }

    @Test void joiningNodeWaitsForCacheCreationThenDrainsExistingQueue() {
        try (ReplicationFixture f = new ReplicationFixture()) {
            ClusterNode node = f.node("replica", false); f.cache.put("key", "value");
            node.setComSocket(f.socket()); f.creation = Promise.promise();
            f.caching.getTopologyChangeHandler().topologyChanged(TopologyChangeEventType.NODE_JOINED, node); f.run();
            assertTrue(f.sent.isEmpty());
            f.creation.complete(); f.run();
            assertEquals(1, f.sent.size()); f.ack(0); f.ack(1); f.ack(2);
            assertTrue(f.cache.getRemoteQueue().isEmpty());
        }
    }

    @Test void schedulerErrorsRetainBlockedRecordsAndRecoveryCanRetry() {
        for (boolean timerError : new boolean[] {false, true}) {
            try (ReplicationFixture f = new ReplicationFixture()) {
                f.node("replica", true);
                RuntimeException failure = new IllegalStateException("scheduler unavailable");
                if (timerError) f.timerFailure = failure; else f.schedulingFailure = failure;
                Future<Object> result = f.cache.put("key", "value"); f.run();
                assertTrue(result.failed()); assertSame(failure, result.cause());
                assertEquals(1, f.cache.getRemoteQueue().size());
                assertTrue(f.cache.getRemoteQueue().values().iterator().next().isBlocked());
                f.caching.retryRemoteCacheQueue("replica"); f.run(); f.ack(0);
                assertTrue(f.cache.getRemoteQueue().isEmpty()); assertTrue(f.timers.isEmpty());
            }
        }
    }

    @Test void replicaWithoutOrderedProtocolAcknowledgementCannotSilentlyDrainQueue() {
        try (ReplicationFixture f = new ReplicationFixture()) {
            f.cache.getConfig().getReplication().setMaxAttempts(1); f.node("replica", true);
            Future<Object> result = f.cache.put("key", "value"); f.run();
            TCPMessage legacy = new TCPMessage(); legacy.setStatus(AsyncMessageStatus.SUCCEEDED);
            f.sent.getFirst().reply().handle(legacy); f.run();
            assertTrue(result.failed()); assertEquals(1, f.cache.getRemoteQueue().size());
            assertTrue(f.cache.getRemoteQueue().values().iterator().next().isBlocked());
        }
    }

    @Test void concurrentAckAndFailureClaimOneAttemptAndDoNotLeakRequestBudget() throws Exception {
        try (ReplicationFixture f = new ReplicationFixture("primary", 1)) {
            f.node("replica", true);
            var workers = java.util.concurrent.Executors.newFixedThreadPool(2);
            try {
                for (int i = 0; i < 40; i++) {
                    Future<Object> result = f.cache.put("key", i); f.run();
                    int index = f.sent.size() - 1;
                    var callback = f.sent.get(index).reply();
                    var ack = f.success(index, List.of());
                    var calls = new java.util.concurrent.atomic.AtomicInteger();
                    result.onComplete(ignored -> calls.incrementAndGet());
                    var barrier = new java.util.concurrent.CyclicBarrier(2);
                    var contenders = List.<java.util.concurrent.Callable<Void>>of(
                            () -> { barrier.await(); callback.handle(ack); return null; },
                            () -> { barrier.await(); callback.handle(new TCPMessage(new IllegalStateException("write failed"))); return null; });
                    for (var contender : workers.invokeAll(contenders)) contender.get();
                    f.run();
                    if (!result.isComplated()) { f.nextTimer(); f.ack(index + 1); }
                    assertTrue(result.succeeded()); assertEquals(1, calls.get());
                    assertTrue(f.cache.getRemoteQueue().isEmpty()); assertTrue(f.timers.isEmpty());
                }
            } finally { workers.shutdownNow(); }
        }
    }

    @Test void retriesBackOffWithJitterAndStopAtConfiguredDelayCap() {
        try (ReplicationFixture f = new ReplicationFixture()) {
            f.cache.getConfig().getReplication().setMaxAttempts(5).setRetryDelayMs(10).setMaxRetryDelayMs(25);
            f.node("replica", true); f.cache.put("key", "value"); f.run();
            for (int attempt = 0; attempt < 4; attempt++) {
                f.fail(attempt, new IllegalStateException("retry"));
                long delay = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(
                        f.timers.values().iterator().next().at() - f.now.get());
                long base = Math.min(25, 10L << attempt);
                assertTrue(delay >= base); assertTrue(delay <= Math.min(25, base + base / 4) + 1);
                f.nextTimer();
            }
            assertEquals(5, f.sent.size()); f.ack(4);
            assertTrue(f.cache.getRemoteQueue().isEmpty()); assertTrue(f.timers.isEmpty());
        }
    }

    @Test void topologyRepairsKnownSocketWithoutScanningUnrelatedMembers() {
        try (ReplicationFixture f = new ReplicationFixture()) {
            var node = f.node("replica", false); f.cache.put("key", "value");
            var inbound = f.socket(); f.cluster.getCommunicationSpi().getCommClients().put(node.id(), inbound);
            ClusterNode unrelated = new ClusterNode() {
                @Override public com.approok.core.socket.tcp.TCPMessageSocket getComSocket() {
                    throw new AssertionError("Steady-state topology event must not scan unrelated sockets");
                }
            };
            unrelated.setId("unrelated"); f.cluster.getNodes().put(unrelated.id(), unrelated);
            f.caching.getTopologyChangeHandler().topologyChanged(TopologyChangeEventType.NODE_RECONNECTED, node); f.run();
            assertSame(inbound, node.getComSocket()); assertEquals(1, f.sent.size());
            f.ack(0); assertTrue(f.cache.getRemoteQueue().isEmpty());
        }
    }
}
