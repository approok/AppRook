package com.approok.cache;

import com.approok.core.async.*;
import com.approok.core.json.JsonObject;
import com.approok.core.message.TCPMessage;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class CacheReplicationSnapshotTest {
    @Test void streamedMetadataAndUnorderedLegacySnapshotCannotEraseAcknowledgedWrites() {
        try (ReplicationFixture f = new ReplicationFixture(); ReplicationFixture receiver = new ReplicationFixture("replica", 64)) {
            f.node("replica", true); f.cache.put("key", "delivered"); f.run();
            assertTrue(f.apply(0, receiver).succeeded()); f.ack(0);
            CacheSyncHolder metadata = new CacheSyncHolder(); metadata.setStreamedSnapshot(true);
            metadata.getCacheInfo().add(new JsonObject().put("name", "data").encode());
            List<AsyncResult<Void>> replies = new ArrayList<>();
            receiver.caching.getCacheMessageHandler().syncResponse(metadata, replies::add);
            assertTrue(replies.getFirst().succeeded()); assertEquals("delivered", receiver.cache.get("key"));
            metadata.setStreamedSnapshot(false); replies.clear();
            receiver.caching.getCacheMessageHandler().syncResponse(metadata, replies::add);
            assertTrue(replies.getFirst().failed()); assertEquals("delivered", receiver.cache.get("key"));
        }
    }

    @Test void emptySnapshotClearsStaleReplicaThroughOrderedAcknowledgedOperation() {
        try (ReplicationFixture f = new ReplicationFixture(); ReplicationFixture receiver = new ReplicationFixture("replica", 64)) {
            var node = f.node("replica", true); receiver.cache.store().put("stale", "value");
            List<AsyncResult<Void>> completion = new ArrayList<>();
            f.cache.replaceSnapshotToRemote(node, completion::add); f.run();
            assertTrue(completion.isEmpty()); assertTrue(f.sent.getFirst().message().isReplicationSnapshotClear());
            assertTrue(f.apply(0, receiver).succeeded()); f.ack(0);
            assertTrue(receiver.cache.store().isEmpty()); assertTrue(completion.getFirst().succeeded());
        }
    }

    @Test void snapshotAdmissionFailureDoesNotEnqueuePartialClearOrLoseExistingRecord() {
        try (ReplicationFixture f = new ReplicationFixture()) {
            var node = f.node("replica", false); f.cache.getConfig().getReplication().setMaxPendingEntries(2);
            f.cache.put("key", "value"); node.setComSocket(f.socket());
            List<AsyncResult<Void>> result = new ArrayList<>();
            f.cache.replaceSnapshotToRemote(node, result::add); f.run();
            assertTrue(result.getFirst().failed()); assertEquals(1, f.cache.getRemoteQueue().size());
            assertTrue(f.sent.isEmpty());
            f.ready(node); assertFalse(f.sent.getFirst().message().isReplicationSnapshotClear()); f.ack(0);
            assertTrue(f.cache.getRemoteQueue().isEmpty());
        }
    }

    @Test void liveWriteCannotOvertakeSnapshotAndLostClearAckDoesNotClearTwice() {
        try (ReplicationFixture f = new ReplicationFixture(); ReplicationFixture receiver = new ReplicationFixture("replica", 64)) {
            var node = f.node("replica", true); f.cache.store().put("key", "snapshot"); receiver.cache.store().put("old", "stale");
            List<AsyncResult<Void>> snapshot = new ArrayList<>();
            f.cache.replaceSnapshotToRemote(node, snapshot::add);
            Future<Object> live = f.cache.put("key", "live"); f.run();
            assertTrue(f.apply(0, receiver).succeeded()); receiver.cache.putLocal("unrelated", "preserve");
            f.nextTimer(); f.nextTimer();
            assertTrue(f.apply(1, receiver).succeeded()); assertEquals("preserve", receiver.cache.get("unrelated")); f.ack(1);
            assertEquals("snapshot", f.sent.get(2).message().getValue());
            assertTrue(f.apply(2, receiver).succeeded()); f.ack(2);
            assertTrue(snapshot.getFirst().succeeded()); assertFalse(live.isComplated());
            assertEquals("live", f.sent.get(3).message().getValue());
            assertTrue(f.apply(3, receiver).succeeded()); f.ack(3);
            assertTrue(live.succeeded()); assertEquals("live", receiver.cache.get("key"));
        }
    }

    @Test void syncRequestStreamsOnlyToRequesterInsteadOfBroadcastingCatalogData() {
        try (ReplicationFixture f = new ReplicationFixture()) {
            f.node("replica", true); f.node("unrelated", true); f.cache.store().put("key", "value");
            List<AsyncResult<CacheSyncHolder>> replies = new ArrayList<>();
            f.caching.getCacheMessageHandler().syncRequest(new TCPMessage().setNodeId("replica"), replies::add); f.run();
            assertEquals(1, replies.size()); assertTrue(replies.getFirst().succeeded());
            assertTrue(replies.getFirst().result().isStreamedSnapshot()); assertTrue(replies.getFirst().result().getEntries().isEmpty());
            assertEquals("replica", f.sent.getFirst().node().id()); f.ack(0); f.ack(1);
            assertEquals(2, f.sent.size()); assertTrue(f.sent.stream().allMatch(sent -> sent.node().id().equals("replica")));
        }
    }

    @Test void metadataSynchronizationFailureIsNotReportedAsSuccess() {
        try (ReplicationFixture f = new ReplicationFixture()) {
            f.node("replica", true);
            List<AsyncResult<Void>> results = new ArrayList<>();
            f.caching.synchronizeToCluster(results::add);
            assertTrue(results.isEmpty()); assertNotNull(f.syncReply);
            Throwable failure = new IllegalStateException("sync failed");
            f.syncReply.handle(new TCPMessage(failure));
            assertEquals(1, results.size()); assertTrue(results.getFirst().failed());
            assertSame(failure, results.getFirst().cause());
        }
    }

    @Test void primaryWithoutLocalDataCannotEraseReplicasWithAnEmptySnapshot() {
        try (ReplicationFixture f = new ReplicationFixture()) {
            var node = f.node("replica", true); f.storeNode = false;
            List<AsyncResult<Void>> result = new ArrayList<>();
            f.cache.replaceSnapshotToRemote(node, result::add); f.run();
            assertTrue(result.getFirst().failed()); assertTrue(f.sent.isEmpty());
            assertTrue(f.cache.getRemoteQueue().isEmpty());
        }
    }

    @Test void startupSocketWaitIsBoundedAndPropagatesTimeout() {
        try (ReplicationFixture f = new ReplicationFixture()) {
            f.node("replica", false);
            List<AsyncResult<Void>> results = new ArrayList<>();
            f.caching.synchronizeToCluster(results::add);
            for (int attempt = 0; attempt < 20; attempt++) f.nextTimer();
            assertEquals(1, results.size()); assertTrue(results.getFirst().failed());
            assertTrue(results.getFirst().cause() instanceof java.util.concurrent.TimeoutException);
            assertTrue(f.timers.isEmpty()); assertNull(f.syncReply);
        }
    }

    @Test void startupWaitStopsWhenNodeLeavesInsteadOfRetryingStaleNodeForever() {
        try (ReplicationFixture f = new ReplicationFixture()) {
            f.node("replica", false);
            List<AsyncResult<Void>> results = new ArrayList<>();
            f.caching.synchronizeToCluster(results::add);
            f.cluster.getNodes().remove("replica"); f.nextTimer();
            assertEquals(1, results.size()); assertTrue(results.getFirst().failed());
            assertTrue(f.timers.isEmpty()); assertNull(f.syncReply);
        }
    }
}
