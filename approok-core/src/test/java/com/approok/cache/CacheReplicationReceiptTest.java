package com.approok.cache;

import com.approok.cache.query.expr.CacheQuery;
import com.approok.core.async.*;
import com.approok.core.buffer.Buffer;
import com.approok.core.json.JsonObject;
import com.approok.core.message.TCPMessage;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class CacheReplicationReceiptTest {
    @Test void lostPutAckDoesNotApplyOrNotifyTwice() {
        try (ReplicationFixture f = new ReplicationFixture(); ReplicationFixture receiver = new ReplicationFixture("replica", 64)) {
            AtomicInteger updates = new AtomicInteger();
            receiver.cache.addEntryUpdateListeners((type, key, oldValue, value) -> updates.incrementAndGet());
            f.node("replica", true); Future<Object> result = f.cache.put("key", "value"); f.run();
            assertTrue(f.apply(0, receiver).succeeded()); assertEquals(1, updates.get());
            f.nextTimer(); f.nextTimer();
            assertTrue(f.apply(1, receiver).succeeded()); f.ack(1); f.ack(0);
            assertTrue(result.succeeded()); assertEquals(1, updates.get());
            assertEquals("value", receiver.cache.get("key")); assertTrue(f.cache.getRemoteQueue().isEmpty());
        }
    }

    @SuppressWarnings("unchecked")
    @Test void lostRemoveAckDoesNotDeleteNewerValuesAndReturnsOriginalRemovedKeys() {
        try (ReplicationFixture f = new ReplicationFixture(); ReplicationFixture receiver = new ReplicationFixture("replica", 64)) {
            f.node("replica", true); f.cache.store().put("old", "value"); receiver.cache.store().put("old", "value");
            Future<List<Object>> result = f.cache.remove(CacheQuery.all()); f.run();
            assertEquals(List.of("old"), f.apply(0, receiver).result());
            receiver.cache.putLocal("new", "preserve");
            f.nextTimer(); f.nextTimer();
            AsyncResult<?> duplicate = f.apply(1, receiver);
            assertTrue(duplicate.succeeded()); assertEquals(List.of("old"), duplicate.result());
            f.ack(1, (List<Object>) duplicate.result());
            assertTrue(result.succeeded()); assertEquals(List.of("old"), result.result());
            assertEquals("preserve", receiver.cache.get("new")); assertNull(receiver.cache.get("old"));
        }
    }

    @Test void staleMutationCannotOverwriteAValueAfterLaterMutationWasAcknowledged() {
        try (ReplicationFixture f = new ReplicationFixture(); ReplicationFixture receiver = new ReplicationFixture("replica", 64)) {
            f.node("replica", true); f.cache.put("key", "old"); f.run();
            assertTrue(f.apply(0, receiver).succeeded()); f.ack(0);
            f.cache.put("key", "new"); f.run(); assertTrue(f.apply(1, receiver).succeeded()); f.ack(1);
            assertTrue(f.apply(0, receiver).succeeded()); assertEquals("new", receiver.cache.get("key"));
        }
    }

    @Test void missingCacheFailsBothOperationsAndQueueRecoversWhenCacheAppears() {
        try (ReplicationFixture f = new ReplicationFixture(); ReplicationFixture receiver = new ReplicationFixture("replica", 64)) {
            receiver.caching.getCaches().remove("data");
            f.node("replica", true); Future<Object> result = f.cache.put("key", "value"); f.run();
            AsyncResult<?> missing = f.apply(0, receiver);
            assertTrue(missing.failed()); f.fail(0, missing.cause());
            assertFalse(result.isComplated()); assertEquals(1, f.cache.getRemoteQueue().size());
            List<AsyncResult<List<Object>>> removals = new ArrayList<>();
            CacheMessage<Object> remove = CacheMessage.fromQuery(receiver.cache, CacheQuery.all());
            receiver.caching.getCacheMessageHandler().remove(remove, removals::add);
            assertEquals(1, removals.size()); assertTrue(removals.getFirst().failed());
            receiver.caching.addCache(receiver.cache); f.nextTimer();
            assertTrue(f.apply(1, receiver).succeeded()); f.ack(1); assertTrue(result.succeeded());
        }
    }

    @Test void receiverRejectsObsoletePrimaryAndNodeThatDoesNotStoreCache() {
        try (ReplicationFixture f = new ReplicationFixture(); ReplicationFixture receiver = new ReplicationFixture("replica", 64)) {
            f.node("replica", true); f.cache.put("key", "old-owner"); f.run();
            receiver.cache.setPrimaryNodeId("new-primary");
            assertTrue(f.apply(0, receiver).failed()); assertNull(receiver.cache.get("key"));
            receiver.cache.setPrimaryNodeId("primary"); receiver.storeNode = false;
            assertTrue(f.apply(0, receiver).failed()); assertNull(receiver.cache.get("key"));
        }
    }

    @Test void receiptCapacityDoesNotEvictProtectionForEarlierStreams() {
        try (ReplicationFixture f = new ReplicationFixture(); ReplicationFixture receiver = new ReplicationFixture("replica", 64)) {
            receiver.cache.getConfig().getReplication().setMaxReceiptStreams(1);
            f.node("replica", true); f.cache.put("key", "old"); f.run();
            assertTrue(f.apply(0, receiver).succeeded());
            receiver.cache.putLocal("key", "later");
            CacheMessage<?> otherStream = f.sent.getFirst().message().copy(); otherStream.setReplicationStream("another-incarnation");
            List<AsyncResult<Void>> results = new ArrayList<>();
            receiver.caching.getCacheMessageHandler().put(otherStream, results::add);
            assertTrue(results.getFirst().failed());
            assertTrue(f.apply(0, receiver).succeeded()); assertEquals("later", receiver.cache.get("key"));
        }
    }

    @Test void listenerExceptionDoesNotCauseRepeatedMutationOnRetry() {
        try (ReplicationFixture f = new ReplicationFixture(); ReplicationFixture receiver = new ReplicationFixture("replica", 64)) {
            AtomicInteger calls = new AtomicInteger();
            receiver.cache.addEntryUpdateListeners((type, key, oldValue, value) -> {
                calls.incrementAndGet(); throw new IllegalStateException("observer failed");
            });
            f.node("replica", true); f.cache.put("key", "value"); f.run();
            assertTrue(f.apply(0, receiver).succeeded()); assertTrue(f.apply(0, receiver).succeeded());
            assertEquals(1, calls.get()); assertEquals("value", receiver.cache.get("key"));
        }
    }

    @Test void creatingExistingReplicaDoesNotWriteItsStaleValuesBackToPrimary() {
        try (ReplicationFixture receiver = new ReplicationFixture("replica", 64)) {
            receiver.node("primary", true); receiver.cache.store().put("key", "stale");
            JsonObject info = new JsonObject().put("name", "data").put("primaryNodeId", "primary");
            Buffer payload = info.toBuffer(); TCPMessage request;
            try { request = new TCPMessage(payload); } finally { payload.release(); }
            List<AsyncResult<Void>> replies = new ArrayList<>();
            receiver.caching.getCacheMessageHandler().create(request, replies::add); receiver.run();
            assertEquals(1, replies.size()); assertTrue(replies.getFirst().succeeded());
            assertTrue(receiver.sent.isEmpty());
        }
    }

    @Test void receiptByteLimitRejectsRemovalBeforeMutatingReplica() {
        try (ReplicationFixture f = new ReplicationFixture(); ReplicationFixture receiver = new ReplicationFixture("replica", 64)) {
            receiver.cache.getConfig().getReplication().setMaxReceiptBytes(1);
            f.node("replica", true); f.cache.store().put("key", "value"); receiver.cache.store().put("key", "value");
            f.cache.remove(CacheQuery.all()); f.run();
            assertTrue(f.apply(0, receiver).failed()); assertEquals("value", receiver.cache.get("key"));
            receiver.cache.getConfig().getReplication().setMaxReceiptBytes(1024);
            assertTrue(f.apply(0, receiver).succeeded()); assertNull(receiver.cache.get("key"));
        }
    }

    @Test void invalidCacheDefinitionFailsCreationInsteadOfAcknowledgingMissingCache() {
        try (ReplicationFixture receiver = new ReplicationFixture("replica", 64)) {
            JsonObject invalid = new JsonObject().put("name", "missing").put("type", "unsupported");
            Buffer payload = invalid.toBuffer();
            TCPMessage request;
            try { request = new TCPMessage(payload); } finally { payload.release(); }
            List<AsyncResult<Void>> replies = new ArrayList<>();
            receiver.caching.getCacheMessageHandler().create(request, replies::add);
            assertEquals(1, replies.size()); assertTrue(replies.getFirst().failed());
            assertNull(receiver.caching.getCache("missing"));
        }
    }
}
