package com.approok.cache;

import com.approok.cache.query.expr.CacheQuery;
import com.approok.core.type.TcpMessageCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class CacheDurabilityTest {
    @TempDir Path root;

    private void crash(String mode, int expected) throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString();
        Process child = new ProcessBuilder(java, "-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                DurableCacheProcess.class.getName(), mode, root.toString()).redirectErrorStream(true)
                .redirectOutput(root.resolve(mode + ".log").toFile()).start();
        try {
            assertTrue(child.waitFor(25, TimeUnit.SECONDS), "Crash helper timed out");
            assertEquals(expected, child.exitValue(), () -> {
                try { return Files.readString(root.resolve(mode + ".log")); } catch (Exception e) { return e.toString(); }
            });
        } finally { if (child.isAlive()) child.destroyForcibly().waitFor(); }
    }
    private ReplicationFixture sender() { return new ReplicationFixture("primary-v2", 64, root.resolve("sender")); }
    private ReplicationFixture receiver() { return new ReplicationFixture("replica-v2", 64, root.resolve("receiver")); }
    private void connect(ReplicationFixture sender, ReplicationFixture receiver) {
        sender.cache.setPrimaryNodeId(sender.context.id());
        receiver.node(sender.context.id(), true).setCacheReplicationIdentity(sender.context.getCacheReplicationIdentity());
        receiver.cache.setPrimaryNodeId(sender.context.id());
        var target = sender.node(receiver.context.id(), true);
        target.setCacheReplicationIdentity(receiver.context.getCacheReplicationIdentity());
        sender.ready(target);
    }

    @Test void killedSenderRestoresFrozenOperationsInOrderAndContinuesSequence() throws Exception {
        crash("enqueue", 23);
        String stream;
        try (var sender = sender(); var receiver = receiver()) {
            assertEquals("last", sender.cache.store().get("k"));
            assertEquals(3, sender.cache.getRemoteQueue().size());
            stream = sender.cache.getRemoteQueue().get(1L).getMessage().getReplicationStream();
            connect(sender, receiver);
            assertEquals(1, sender.sent.size());
            assertEquals("first", sender.sent.getFirst().message().getValue());
            assertTrue(sender.apply(0, receiver).succeeded()); sender.ack(0);
            assertEquals(TcpMessageCode.TCP_COM_CACHE_REMOVE, sender.sent.get(1).message().getCode());
            assertEquals(List.of("k"), sender.apply(1, receiver).result()); sender.ack(1, List.of("k"));
            assertTrue(sender.apply(2, receiver).succeeded()); sender.ack(2);
            assertEquals("last", receiver.cache.store().get("k"));
            assertTrue(sender.cache.getRemoteQueue().isEmpty());
            assertEquals(List.of(1L, 2L, 3L), sender.sent.stream().map(s -> s.message().getReplicationSequence()).toList());
            assertTrue(sender.sent.stream().allMatch(s -> stream.equals(s.message().getReplicationStream())));
        }
        try (var sender = sender(); var receiver = receiver()) {
            assertTrue(sender.cache.getRemoteQueue().isEmpty());
            connect(sender, receiver);
            sender.cache.put("next", "four"); sender.run();
            assertEquals(4L, sender.sent.getFirst().message().getReplicationSequence());
            assertEquals(stream, sender.sent.getFirst().message().getReplicationStream());
        }
    }

    @Test void receiverAndSenderCrashAfterApplyBeforeAckDoesNotApplyTwice() throws Exception {
        crash("enqueue", 23); crash("apply", 24);
        try (var sender = sender(); var receiver = receiver()) {
            AtomicInteger notifications = new AtomicInteger();
            receiver.cache.addEntryUpdateListeners((event, key, old, value) -> notifications.incrementAndGet());
            assertEquals("first", receiver.cache.store().get("k"));
            connect(sender, receiver);
            assertTrue(sender.apply(0, receiver).succeeded()); sender.ack(0);
            assertEquals(0, notifications.get(), "Recovered PUT must only be acknowledged");
            sender.apply(1, receiver); sender.ack(1, List.of("k"));
            sender.apply(2, receiver); sender.ack(2);
            assertEquals(1, notifications.get());
            assertEquals(Map.of("k", "last"), receiver.cache.store());
        }
    }

    @Test void receiverProcessCrashesWhileSenderRemainsAliveAndRetriesWithoutRepeatingMutation() throws Exception {
        try (var sender = sender()) {
            sender.cache.setPrimaryNodeId(sender.context.id()); String identity;
            try (var receiver = receiver()) { identity = receiver.context.getCacheReplicationIdentity(); }
            var target = sender.node("replica-v2", true); target.setCacheReplicationIdentity(identity);
            var result = sender.cache.put("k", "once"); sender.run();
            Files.write(root.resolve("incoming.bin"), org.apache.commons.lang3.SerializationUtils.serialize(sender.sent.getFirst().message().copy()));
            crash("receive", 27); assertFalse(result.isComplated());
            sender.nextTimer(); sender.nextTimer(); // lost ACK, then retry the same operation
            try (var receiver = receiver()) {
                receiver.cache.setPrimaryNodeId(sender.context.id()); AtomicInteger notifications = new AtomicInteger();
                receiver.cache.addEntryUpdateListeners((event, key, old, value) -> notifications.incrementAndGet());
                assertEquals("once", receiver.cache.store().get("k"));
                assertTrue(sender.apply(1, receiver).succeeded()); sender.ack(1);
                assertTrue(result.succeeded()); assertEquals(0, notifications.get()); assertTrue(sender.cache.getRemoteQueue().isEmpty());
            }
        }
    }

    @Test void forcedAckSurvivesCrashBeforeMemoryDequeue() throws Exception {
        crash("enqueue", 23); crash("ack", 25);
        try (var sender = sender(); var receiver = receiver()) {
            assertEquals(Set.of(2L, 3L), sender.cache.getRemoteQueue().keySet());
            connect(sender, receiver);
            assertEquals(2L, sender.sent.getFirst().message().getReplicationSequence());
        }
    }

    @Test void receiverRecoversDataAndReceiptWhenKilledBeforeRamMutation() throws Exception {
        crash("commit", 26);
        try (var receiver = receiver()) {
            assertEquals("value", receiver.cache.store().get("committed"));
            AtomicInteger notifications = new AtomicInteger();
            receiver.cache.addEntryUpdateListeners((event, key, old, value) -> notifications.incrementAndGet());
            CacheMessage<Object> duplicate = CacheMessage.from(receiver.cache, "committed", "value");
            duplicate.setNodeId("primary"); duplicate.setPrimaryNodeId("primary");
            duplicate.setReplicationStream("commit-stream"); duplicate.setReplicationSequence(1);
            duplicate.setCode(TcpMessageCode.TCP_COM_CACHE_PUT); duplicate.setDurableReplication(true);
            receiver.cache.applyReplication(duplicate);
            assertTrue(duplicate.isDurableReceipt()); assertEquals(0, notifications.get());
        }
    }

    @Test void lostRemoveAckAfterRestartReturnsOriginalKeysAndPreservesNewWrites() {
        try (var sender = sender(); var receiver = receiver()) {
            connect(sender, receiver);
            sender.cache.put("old", "value"); sender.run(); sender.apply(0, receiver); sender.ack(0);
            sender.cache.remove(CacheQuery.all()); sender.run();
            assertEquals(List.of("old"), sender.apply(1, receiver).result());
            receiver.cache.putLocal("new", "survivor");
        }
        try (var sender = sender(); var receiver = receiver()) {
            connect(sender, receiver);
            assertEquals(List.of("old"), sender.apply(0, receiver).result());
            assertEquals(Map.of("new", "survivor"), receiver.cache.store());
            sender.ack(0, List.of("old")); assertTrue(sender.cache.getRemoteQueue().isEmpty());
        }
        try (var sender = sender(); var receiver = receiver()) {
            assertTrue(sender.cache.getRemoteQueue().isEmpty()); assertEquals(Map.of("new", "survivor"), receiver.cache.store());
        }
    }

    @Test void gracefulClosePreservesPendingButExplicitDisposeResetsCache() {
        try (var sender = sender(); var receiver = receiver()) {
            sender.cache.setPrimaryNodeId(sender.context.id());
            var target = sender.node("offline", false); target.setCacheReplicationIdentity(receiver.context.getCacheReplicationIdentity());
            assertTrue(sender.cache.put("k", "v").succeeded());
        }
        try (var sender = sender()) {
            assertEquals(1, sender.cache.getRemoteQueue().size());
            assertDoesNotThrow(() -> sender.caching.disposeCache("data"));
            assertTrue(sender.cache.put("after-disposal", "rejected").failed());
        }
        try (var sender = sender()) {
            assertTrue(sender.cache.getRemoteQueue().isEmpty()); assertTrue(sender.cache.store().isEmpty());
        }
    }

    @Test void exhaustedLaneRemainsBlockedAcrossRestartUntilExplicitRetry() {
        try (var sender = sender(); var receiver = receiver()) {
            connect(sender, receiver); sender.cache.getConfig().getReplication().setMaxAttempts(1);
            sender.cache.put("k", "v"); sender.run(); sender.fail(0, new IllegalStateException("unavailable"));
            assertTrue(sender.cache.getRemoteQueue().get(1L).isBlocked());
        }
        try (var sender = sender(); var receiver = receiver()) {
            connect(sender, receiver); assertTrue(sender.sent.isEmpty());
            sender.caching.retryRemoteCacheQueue(receiver.context.id()); sender.run();
            assertEquals(1, sender.sent.size()); sender.apply(0, receiver); sender.ack(0);
            assertTrue(sender.cache.getRemoteQueue().isEmpty());
        }
    }

    @Test void exclusiveDirectoryOwnershipAndPersistentIdentity() {
        String identity;
        try (var first = sender()) {
            identity = first.context.getCacheReplicationIdentity();
            assertThrows(IllegalStateException.class, this::sender);
        }
        try (var second = sender()) { assertEquals(identity, second.context.getCacheReplicationIdentity()); }
    }

    @Test void restartedReplicaWithNewDiscoveryIdReusesItsOrderedLane() {
        try (var sender = sender()) {
            sender.cache.setPrimaryNodeId(sender.context.id());
            String identity;
            try (var receiver = receiver()) {
                identity = receiver.context.getCacheReplicationIdentity();
                var offline = sender.node("old-replica-id", false); offline.setCacheReplicationIdentity(identity);
                assertTrue(sender.cache.put("k", "first").succeeded());
                assertTrue(sender.cache.put("k", "second").succeeded());
            }
            sender.cluster.getNodes().remove("old-replica-id");
            try (var receiver = new ReplicationFixture("new-replica-id", 64, root.resolve("receiver"))) {
                receiver.cache.setPrimaryNodeId(sender.context.id());
                assertEquals(identity, receiver.context.getCacheReplicationIdentity());
                var restarted = sender.node("new-replica-id", true); restarted.setCacheReplicationIdentity(identity);
                sender.ready(restarted);
                assertEquals(1, sender.sent.size()); assertEquals("first", sender.sent.getFirst().message().getValue());
                sender.cache.put("k", "third"); sender.run(); assertEquals(1, sender.sent.size());
                for (int index = 0; index < 3; index++) {
                    assertEquals("new-replica-id", sender.sent.get(index).node().id());
                    sender.apply(index, receiver); sender.ack(index);
                }
                assertEquals("third", receiver.cache.store().get("k")); assertTrue(sender.cache.getRemoteQueue().isEmpty());
            }
        }
    }

    @Test void failedAckDiskCommitRetainsRecordAndRecoveryDeduplicatesIt() throws Exception {
        try (var sender = sender(); var receiver = receiver()) {
            connect(sender, receiver); var operation = sender.cache.put("k", "v"); sender.run(); sender.apply(0, receiver);
            var channel = CacheDurableStore.class.getDeclaredField("channel"); channel.setAccessible(true);
            ((java.nio.channels.FileChannel) channel.get(sender.cache.durableStore)).close();
            sender.ack(0);
            assertTrue(operation.failed()); assertEquals(1, sender.cache.getRemoteQueue().size());
            assertTrue(sender.cache.getRemoteQueue().get(1L).isBlocked());
        }
        try (var sender = sender(); var receiver = receiver()) {
            AtomicInteger notifications = new AtomicInteger();
            receiver.cache.addEntryUpdateListeners((event, key, old, value) -> notifications.incrementAndGet());
            connect(sender, receiver); sender.apply(0, receiver); sender.ack(0);
            assertEquals(0, notifications.get()); assertTrue(sender.cache.getRemoteQueue().isEmpty());
        }
    }

    @Test void newIncarnationBeforeOldLeaveCancelsAttemptAndRejectsLateAck() {
        try (var sender = sender(); var receiver = receiver()) {
            connect(sender, receiver); sender.cache.put("k", "first"); sender.cache.put("k", "second"); sender.run();
            sender.apply(0, receiver);
            var replacement = sender.node("replacement", true);
            replacement.setCacheReplicationIdentity(receiver.context.getCacheReplicationIdentity());
            sender.ready(replacement);
            assertEquals(2, sender.sent.size()); assertEquals("replacement", sender.sent.get(1).node().id());
            assertEquals(sender.sent.getFirst().message().getReplicationSequence(), sender.sent.get(1).message().getReplicationSequence());
            sender.ack(0); assertEquals(2, sender.cache.getRemoteQueue().size());
            sender.apply(1, receiver); sender.ack(1);
            sender.apply(2, receiver); sender.ack(2);
            assertEquals("second", receiver.cache.store().get("k")); assertTrue(sender.cache.getRemoteQueue().isEmpty());
        }
    }

    @Test void replayedSnapshotClearCannotEraseWritesAfterItsDurableReceipt() {
        try (var sender = sender(); var receiver = receiver()) {
            connect(sender, receiver); receiver.cache.putLocal("stale", "old");
            sender.cache.putLocal("fresh", "snapshot");
            sender.cache.replaceSnapshotToRemote(sender.cluster.getNodes().get(receiver.context.id()), ignored -> {}); sender.run();
            assertTrue(sender.apply(0, receiver).succeeded());
            assertTrue(receiver.cache.store().isEmpty()); receiver.cache.putLocal("later", "survives");
        }
        try (var sender = sender(); var receiver = receiver()) {
            connect(sender, receiver); sender.apply(0, receiver);
            assertEquals("survives", receiver.cache.store().get("later")); sender.ack(0);
            sender.apply(1, receiver); sender.ack(1);
            assertEquals(Map.of("fresh", "snapshot", "later", "survives"), receiver.cache.store());
        }
    }

    @Test void durableSenderRejectsVolatileReplicaAndUnconfirmedDurableAck() {
        try (var sender = sender(); var receiver = new ReplicationFixture("replica", 64)) {
            sender.cache.setPrimaryNodeId(sender.context.id()); var target = sender.node("replica", true);
            assertTrue(sender.cache.put("k", "v").failed());
            assertTrue(sender.cache.getRemoteQueue().isEmpty());
            target.setCacheReplicationIdentity("identity"); sender.cache.put("k", "v"); sender.run();
            assertTrue(sender.apply(0, receiver).failed());
            var reply = sender.success(0, List.of());
            var buffer = reply.getPayload();
            CacheMessage<?> ack;
            try { ack = org.apache.commons.lang3.SerializationUtils.deserialize(buffer.getBytes()); } finally { buffer.release(); }
            ack.setDurableReceipt(false); var body = ack.serialize();
            try { sender.sent.getFirst().reply().handle(new com.approok.core.message.TCPMessage(body)
                    .setStatus(com.approok.core.type.AsyncMessageStatus.SUCCEEDED)); } finally { body.release(); }
            sender.run(); assertFalse(sender.cache.getRemoteQueue().isEmpty());
        }
    }

    @Test void corruptCacheFailsCreationSynchronouslyBeforeAnyRemoteRequest() throws Exception {
        try (var sender = sender()) { sender.cache("corrupt"); }
        Path journal;
        try (var paths = Files.walk(root.resolve("sender"))) {
            journal = paths.filter(path -> path.getFileName().toString().equals(CachePersistence.fileName("corrupt") + ".wal"))
                    .findFirst().orElseThrow();
        }
        byte[] bytes = Files.readAllBytes(journal); bytes[bytes.length - 2] ^= 4; Files.write(journal, bytes);
        try (var sender = sender()) {
            sender.node("replica", true).setCacheReplicationIdentity("replica");
            AtomicInteger callbacks = new AtomicInteger();
            assertThrows(IllegalStateException.class, () -> sender.caching.createOrGetCache(new CacheConfig<>("corrupt"), cache -> callbacks.incrementAndGet()));
            assertEquals(0, callbacks.get()); assertTrue(sender.sent.isEmpty()); assertNull(sender.caching.getCaches().get("corrupt"));
        }
    }

    @Test void shutdownCompletesCallbacksWithoutHoldingTheServiceMonitor() throws Exception {
        try (var sender = sender(); var receiver = receiver()) {
            connect(sender, receiver); var pending = sender.cache.put("k", "v"); sender.run();
            var held = new java.util.concurrent.CountDownLatch(1);
            var callback = new java.util.concurrent.CountDownLatch(1);
            // The lock holder and closer must run concurrently even on a single-worker common pool.
            var workers = java.util.concurrent.Executors.newFixedThreadPool(2, Thread.ofPlatform().daemon().factory());
            try {
                var holder = workers.submit(() -> {
                    synchronized (sender.cache) {
                        held.countDown();
                        assertTrue(callback.await(3, TimeUnit.SECONDS));
                        assertThrows(IllegalStateException.class, sender.caching::initializePersistence);
                    }
                    return null;
                });
                assertTrue(held.await(3, TimeUnit.SECONDS));
                pending.onFailure(error -> { callback.countDown(); sender.cache.put("after-close", "rejected"); });
                var closing = workers.submit(sender.caching::closeReplication);
                holder.get(4, TimeUnit.SECONDS);
                closing.get(4, TimeUnit.SECONDS);
            } finally {
                workers.shutdownNow();
            }
        }
    }

    @Test void atomicQueuePutRejectsEntireFanoutWhenSecondTargetExceedsOutboxCapacity() throws Exception {
        try (var primary = new ReplicationFixture("primary", 64, root)) {
            var queue = atomicQueue(primary);
            queue.putLocal("k", QueueEntry.create(0, "old"));
            addOfflineTarget(primary, "replica-a");
            addOfflineTarget(primary, "replica-b");
            queue.getConfig().getReplication().setMaxPendingEntries(1);
            Path journal = queueJournal(primary);
            long previousSize = Files.size(journal);
            AtomicInteger notifications = new AtomicInteger();
            queue.addEntryUpdateListeners((event, key, oldValue, newValue) -> notifications.incrementAndGet());

            var rejected = queue.putVal("k", "replacement");

            assertTrue(rejected.failed(), () -> String.valueOf(rejected.cause()));
            assertEquals("old", queue.getValue("k"));
            assertTrue(queue.getRemoteQueue().isEmpty());
            assertTrue(queue.durableStore.state().pending.isEmpty());
            assertEquals(previousSize, Files.size(journal));
            assertEquals(0, notifications.get());
        }
    }

    @Test void atomicQueuePutRejectsCombinedWalFrameWithoutPublishingAnything() throws Exception {
        try (var primary = new ReplicationFixture("primary", 64, root,
                context -> context.getAppRookConfig().setCacheJournalMaxBytes(4096))) {
            var queue = atomicQueue(primary);
            addOfflineTarget(primary, "replica-a");
            addOfflineTarget(primary, "replica-b");
            Path journal = queueJournal(primary);
            long previousSize = Files.size(journal);

            var rejected = queue.putVal("new", "x".repeat(2500));

            assertTrue(rejected.failed(), () -> String.valueOf(rejected.cause()));
            assertTrue(rejected.cause().getMessage().contains("journal transaction exceeds disk capacity"));
            assertTrue(queue.store().isEmpty());
            assertTrue(queue.getRemoteQueue().isEmpty());
            assertTrue(queue.durableStore.state().data.isEmpty());
            assertTrue(queue.durableStore.state().pending.isEmpty());
            assertEquals(previousSize, Files.size(journal));
        }
    }

    @Test void atomicQueuePutRecoversAllTargetsAndTornFrameRecoversNone() throws Exception {
        Path journal;
        long before;
        long after;
        try (var primary = new ReplicationFixture("primary", 64, root)) {
            var queue = atomicQueue(primary);
            queue.putLocal("k", QueueEntry.create(0, "old"));
            addOfflineTarget(primary, "replica-a");
            addOfflineTarget(primary, "replica-b");
            journal = queueJournal(primary);
            before = Files.size(journal);

            var accepted = queue.putVal("k", "replacement");

            assertTrue(accepted.succeeded(), () -> String.valueOf(accepted.cause()));
            assertEquals("replacement", queue.getValue("k"));
            assertEquals(2, queue.getRemoteQueue().size());
            assertTrue(primary.sent.isEmpty());
            after = Files.size(journal);
        }
        try (var recovered = new CacheDurableStore(journal, 256L * 1024 * 1024)) {
            var value = assertInstanceOf(QueueEntry.class, recovered.state().data.get("k"));
            assertEquals("replacement", value.getValue());
            assertEquals(Set.of("replica-a", "replica-b"),
                    recovered.state().pending.values().stream().map(CacheDurableStore.Pending::nodeId)
                            .collect(java.util.stream.Collectors.toSet()));
        }
        try (FileChannel wal = FileChannel.open(journal, StandardOpenOption.WRITE)) {
            wal.truncate(after - 1);
            wal.force(true);
        }
        try (var recovered = new CacheDurableStore(journal, 256L * 1024 * 1024)) {
            assertEquals(before, Files.size(journal));
            var value = assertInstanceOf(QueueEntry.class, recovered.state().data.get("k"));
            assertEquals("old", value.getValue());
            assertTrue(recovered.state().pending.isEmpty());
        }
    }

    @Test void atomicQueuePutStillWaitsForOnlineAckAndRetainsOfflineDelivery() {
        try (var primary = new ReplicationFixture("primary", 64, root)) {
            var queue = atomicQueue(primary);
            var online = primary.node("online", true);
            online.setCacheReplicationIdentity("online-identity");
            addOfflineTarget(primary, "offline");

            var accepted = queue.putVal("k", "value");

            assertFalse(accepted.isComplated());
            assertEquals("value", queue.getValue("k"));
            assertEquals(2, queue.getRemoteQueue().size());
            primary.run();
            assertEquals(1, primary.sent.size());
            primary.ack(0);
            assertTrue(accepted.succeeded());
            var remaining = queue.getRemoteQueue().values().iterator().next();
            assertEquals("offline", remaining.getTargetNodeId());
            assertEquals(1, queue.getRemoteQueue().size());
        }
    }

    private static QueueCache<String> atomicQueue(ReplicationFixture primary) {
        var queue = new QueueCache<String>(primary.cluster, primary.context);
        queue.config = new QueueCacheConfig<>("atomic-queue");
        queue.setName(queue.config.getName());
        queue.setPrimaryNodeId(primary.context.id());
        primary.caching.addCache(queue);
        return queue;
    }

    private static void addOfflineTarget(ReplicationFixture primary, String id) {
        primary.node(id, false).setCacheReplicationIdentity(id + "-identity");
    }

    private Path queueJournal(ReplicationFixture primary) {
        return root.resolve(CachePersistence.fileName(primary.context.getClusterName() + ":" + primary.context.getName()))
                .resolve(CachePersistence.fileName("atomic-queue") + ".wal");
    }

}
