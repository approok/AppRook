package com.approok.cache;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.async.Promise;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.socket.SocketAddress;
import com.approok.core.type.TopologyChangeEventType;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CacheRebalanceDisposalTest {
    @Test void lateSuccessCannotSnapshotDisposedCacheOrAffectItsReplacement() throws Exception {
        try (ReplicationFixture f = new ReplicationFixture()) {
            f.caching.disposeCache("data");
            var original = new Cache<Object>(f.cluster, f.context) {
                int snapshots;
                { config = new CacheConfig<>("data"); }
                @Override synchronized void replaceSnapshotToRemote(ClusterNode node, Handler<AsyncResult<Void>> handler) {
                    snapshots++;
                    super.replaceSnapshotToRemote(node, handler);
                }
            };
            original.setName("data");
            original.setPrimaryNodeId("primary");
            f.caching.addCache(original);
            beginJoin(f);
            assertTrue(tracked(f, original));
            f.caching.disposeCache("data");
            assertFalse(tracked(f, original));
            var replacement = f.cache("data");

            f.creation.complete();
            f.run();
            assertAll(
                    () -> assertEquals(0, original.snapshots, "obsolete snapshot attempts"),
                    () -> assertFalse(tracked(f, original), "disposed instance retained in replication queue"),
                    () -> assertTrue(f.sent.isEmpty()));
            var write = replacement.put("key", "value");
            f.run();
            assertEquals(1, f.sent.size());
            f.ack(0);
            assertTrue(write.succeeded());
        }
    }

    @Test void lateFailureDoesNotRecreateDisposedQueueState() throws Exception {
        try (ReplicationFixture f = new ReplicationFixture()) {
            beginJoin(f);
            assertTrue(tracked(f, f.cache));
            f.caching.disposeCache("data");
            assertFalse(tracked(f, f.cache));
            f.creation.fail(new IllegalStateException("remote creation failed"));
            f.run();
            assertFalse(tracked(f, f.cache), "late failure retained the disposed cache");
            assertTrue(f.sent.isEmpty());
        }
    }

    @Test void lateSuccessCannotReopenClosedReplication() throws Exception {
        try (ReplicationFixture f = new ReplicationFixture()) {
            beginJoin(f);
            assertTrue(tracked(f, f.cache));
            f.caching.closeReplication();
            assertFalse(tracked(f, f.cache));
            f.creation.complete();
            f.run();
            assertFalse(tracked(f, f.cache), "late callback repopulated a closed queue");
            assertTrue(f.sent.isEmpty());
        }
    }

    @Test void staleJoinCannotPauseAnAlreadyDisposedCache() throws Exception {
        try (ReplicationFixture f = new ReplicationFixture()) {
            f.caching.disposeCache("data");
            f.caching.queue.pause(f.cache, "replica", true);
            assertFalse(tracked(f, f.cache));
        }
    }

    private static void beginJoin(ReplicationFixture f) {
        f.creation = Promise.promise();
        ClusterNode peer = f.node("replica", true);
        peer.setComAddress(SocketAddress.inetSocketAddress(12345, "127.0.0.1"));
        f.caching.getTopologyChangeHandler().topologyChanged(TopologyChangeEventType.NODE_JOINED, peer);
        f.run();
        assertTrue(f.sent.isEmpty());
    }

    // The deterministic fixture has no concurrent pump. Check retention directly without relying on GC timing.
    private static boolean tracked(ReplicationFixture f, CacheWrapper<?> cache) throws ReflectiveOperationException {
        var field = CacheReplicationQueue.class.getDeclaredField("caches");
        field.setAccessible(true);
        return ((Map<?, ?>) field.get(f.caching.queue)).containsKey(cache);
    }
}
