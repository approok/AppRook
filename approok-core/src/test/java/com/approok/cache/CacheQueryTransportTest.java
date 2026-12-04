package com.approok.cache;

import com.approok.cache.query.eval.EvalResult;
import com.approok.cache.query.expr.CacheQuery;
import com.approok.cache.query.model.OrderBy;
import com.approok.cache.query.model.PathRef;
import com.approok.cache.query.model.SortDir;
import com.approok.core.async.AsyncResult;
import com.approok.core.buffer.Buffer;
import com.approok.core.json.JsonObject;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.socket.spi.CommunicationSpi;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.type.TcpMessageCode;
import org.apache.commons.lang3.SerializationUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import static com.approok.cache.query.expr.Q.*;
import static org.junit.jupiter.api.Assertions.*;

class CacheQueryTransportTest {
    @TempDir Path root;

    private static final class Network implements AutoCloseable {
        final ReplicationFixture caller, store;
        final Deque<Runnable> frames = new ArrayDeque<>();
        final CacheHandoffTransportTest.Link outbound, inbound;
        Network(ReplicationFixture caller, ReplicationFixture store) {
            this.caller = caller; this.store = store;
            caller.cluster.setCommunicationSpi(new CommunicationSpi(caller.context, caller.cluster, new CommunicationSpiConfig()));
            store.cluster.setCommunicationSpi(new CommunicationSpi(store.context, store.cluster, new CommunicationSpiConfig()));
            outbound = new CacheHandoffTransportTest.Link(caller, frames);
            inbound = new CacheHandoffTransportTest.Link(store, frames);
            outbound.peer = inbound; inbound.peer = outbound;
            var remoteStore = caller.node(store.context.id(), false); remoteStore.setComSocket(outbound);
            remoteStore.setCacheReplicationIdentity(store.context.getCacheReplicationIdentity());
            var remoteCaller = store.node(caller.context.id(), false); remoteCaller.setComSocket(inbound);
            remoteCaller.setCacheReplicationIdentity(caller.context.getCacheReplicationIdentity());
        }
        void drain() {
            for (int step = 0; step < 1000; step++) {
                caller.run(); store.run();
                if (frames.isEmpty()) return;
                frames.removeFirst().run();
            }
            fail("Cache query transport did not quiesce");
        }
        @Override public void close() { outbound.release(); inbound.release(); }
    }

    @Test void simpleKeyQueryRunsRemotelyThroughProductionFramingAndReply() {
        try (var caller = new ReplicationFixture("client", 64); var store = new ReplicationFixture("store", 64);
             var network = new Network(caller, store)) {
            caller.storeNode = false;
            caller.cache.store().put("user-7", "wrong-local-value");
            store.cache.store().put("user-7", "remote-value");
            store.cache.store().put("other", "not-selected");
            List<AsyncResult<EvalResult<Object>>> replies = new ArrayList<>();
            caller.cache.query(key().eq("user-7").end(), replies::add);
            network.drain();
            assertEquals(1, replies.size());
            assertTrue(replies.getFirst().succeeded(), () -> String.valueOf(replies.getFirst().cause()));
            var result = replies.getFirst().result();
            assertEquals(1, result.getReturned()); assertEquals("user-7", result.getEntries().getFirst().getKey());
            assertEquals("remote-value", result.getEntries().getFirst().getValue());
            assertTrue(caller.cache.getRemoteQueue().isEmpty(), "Read queries must not enter the mutation outbox");
            assertEquals(1, network.inbound.received.size()); assertEquals(1, network.outbound.received.size());
        }
    }

    @Test void filteredOrderingAggregationAndNoMatchRetainTheirJsonQuerySemantics() {
        try (var caller = new ReplicationFixture("client", 64); var store = new ReplicationFixture("store", 64);
             var network = new Network(caller, store)) {
            caller.storeNode = false;
            store.cache.store().put("young", new JsonObject().put("age", 17));
            store.cache.store().put("adult", new JsonObject().put("age", 25));
            store.cache.store().put("older", new JsonObject().put("age", 40));
            CacheQuery query = val("age").gte(18).end()
                    .orderBy(new OrderBy(PathRef.parseValue("age"), SortDir.DESC)).limit(1);
            List<AsyncResult<EvalResult<Object>>> replies = new ArrayList<>();
            caller.cache.query(query, replies::add); network.drain();
            assertEquals(1, replies.size()); assertTrue(replies.getFirst().succeeded(), () -> String.valueOf(replies.getFirst().cause()));
            assertEquals("older", replies.getFirst().result().getEntries().getFirst().getKey());
            replies.clear(); caller.cache.query(val("age").gte(18).end().minBy("age"), replies::add); network.drain();
            assertEquals(1, replies.size()); assertTrue(replies.getFirst().succeeded(), () -> String.valueOf(replies.getFirst().cause()));
            assertEquals("adult", replies.getFirst().result().getEntries().getFirst().getKey());
            replies.clear(); caller.cache.query(key().eq("missing").end(), replies::add); network.drain();
            assertEquals(1, replies.size()); assertTrue(replies.getFirst().succeeded());
            assertNotNull(replies.getFirst().result()); assertEquals(0, replies.getFirst().result().getReturned());
        }
    }

    @Test void filteredRemoveSurvivesOutboxRestartAndOnlyRemovesTheMatchingKey() {
        String receiverIdentity;
        try (var replica = new ReplicationFixture("replica", 64, root.resolve("replica"))) {
            receiverIdentity = replica.context.getCacheReplicationIdentity();
            replica.cache.putLocal("remove", "old"); replica.cache.putLocal("keep", "value");
        }
        try (var primary = new ReplicationFixture("primary", 64, root.resolve("primary"))) {
            primary.cache.putLocal("remove", "old"); primary.cache.putLocal("keep", "value");
            primary.node("replica", false).setCacheReplicationIdentity(receiverIdentity);
            var query = key().eq("remove").end();
            var result = primary.cache.remove(query);
            assertTrue(result.succeeded(), () -> String.valueOf(result.cause()));
            assertEquals(1, primary.cache.getRemoteQueue().size());
            query.where(key().eq("keep")); // A queued operation must keep its original predicate.
        }
        try (var primary = new ReplicationFixture("primary", 64, root.resolve("primary"));
             var replica = new ReplicationFixture("replica", 64, root.resolve("replica"));
             var network = new Network(primary, replica)) {
            primary.ready(primary.cluster.getNodeById("replica")); network.drain();
            assertTrue(primary.cache.getRemoteQueue().isEmpty());
            assertEquals(Map.of("keep", "value"), replica.cache.store());
            assertEquals(Map.of("keep", "value"), primary.cache.store());
        }
    }

    @Test void invalidQueryPayloadReturnsOneFailureWithoutChangingStoredData() {
        try (var caller = new ReplicationFixture("client", 64); var store = new ReplicationFixture("store", 64);
             var network = new Network(caller, store)) {
            store.cache.store().put("keep", "value");
            for (int code : new int[]{TcpMessageCode.TCP_COM_CACHE_QUERY, TcpMessageCode.TCP_COM_CACHE_REMOVE}) {
                CacheMessage<Object> request = new CacheMessage<>();
                request.setCacheName("data"); request.setCode(code);
                Buffer invalid = Buffer.buffer("not a query");
                try { request.setPayload(invalid); } finally { invalid.release(); }
                List<AbstractInteractMessage> replies = new ArrayList<>();
                caller.cluster.getCommunicationSpi().send(caller.cluster.getNodeById("store"), request, replies::add);
                network.drain();
                assertEquals(1, replies.size()); assertTrue(replies.getFirst().failed());
                assertNotNull(replies.getFirst().cause());
                assertEquals(Map.of("keep", "value"), store.cache.store());
            }
        }
    }

    @Test void previouslySerializedQueryFieldRemainsReadableWhenAnOutboxEntryIsRecovered() {
        // Earlier versions stored the CacheQuery field directly. All/limit queries could
        // serialize even though predicates and ordering expressions could not.
        CacheMessage<Object> legacy = new CacheMessage<>();
        legacy.setCode(TcpMessageCode.TCP_COM_CACHE_REMOVE); legacy.setQuery(CacheQuery.all().limit(1));
        byte[] oldMessage = SerializationUtils.serialize(legacy);
        var pending = new CacheDurableStore.Pending(1, "replica", "identity", oldMessage, 0, false, "stream", 1, 0);
        CacheMessage<?> recovered = new CacheRemoteQueueEntry(pending, "stream").getMessage();
        assertNotNull(recovered.getQuery()); assertEquals(1, recovered.getQuery().getLimit());
        Buffer encoded = recovered.serialize();
        try {
            CacheMessage<?> forwarded = SerializationUtils.deserialize(encoded.getBytes());
            assertNotNull(forwarded.getQuery()); assertEquals(1, forwarded.getQuery().getLimit());
            assertEquals("stream", forwarded.getReplicationStream()); assertEquals(1, forwarded.getReplicationSequence());
        } finally { encoded.release(); }
    }
}
