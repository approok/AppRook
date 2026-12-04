package com.approok.cache;

import com.approok.cache.query.aggregate.*;
import com.approok.cache.query.expr.CacheQuery;
import com.approok.cache.query.eval.EvalResult;
import com.approok.core.async.AsyncResult;
import com.approok.core.buffer.Buffer;
import com.approok.core.json.JsonObject;
import com.approok.core.message.*;
import com.approok.core.socket.spi.*;
import com.approok.core.type.TcpMessageCode;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.TimeoutException;
import static com.approok.cache.query.expr.Q.*;
import static com.approok.cache.query.aggregate.AggregateException.Code.*;
import static org.junit.jupiter.api.Assertions.*;

class CacheAggregateTransportTest {
    private static final class Spi extends CommunicationSpi {
        Spi(ReplicationFixture fixture) { super(fixture.context, fixture.cluster, new CommunicationSpiConfig()); }
        void timeoutPending() {
            for (var entry : new ArrayList<>(mRequestQueue.entrySet()))
                if (mRequestQueue.remove(entry.getKey(), entry.getValue()))
                    entry.getValue().handle(new TCPMessage(new TimeoutException("synthetic transport timeout")));
        }
        int pending() { return mRequestQueue.size(); }
        String pendingId() { return mRequestQueue.keySet().iterator().next(); }
    }
    private static final class Network implements AutoCloseable {
        final ReplicationFixture caller = new ReplicationFixture("client", 64);
        final ReplicationFixture store = new ReplicationFixture("primary", 64);
        final Deque<Runnable> frames = new ArrayDeque<>();
        final CacheHandoffTransportTest.Link outbound, inbound;
        final Spi spi;
        Network() {
            caller.deterministicWorkers = true; store.deterministicWorkers = true; caller.storeNode = false;
            spi = new Spi(caller); caller.cluster.setCommunicationSpi(spi);
            store.cluster.setCommunicationSpi(new Spi(store));
            outbound = new CacheHandoffTransportTest.Link(caller, frames);
            inbound = new CacheHandoffTransportTest.Link(store, frames);
            outbound.peer = inbound; inbound.peer = outbound;
            caller.node("primary", false).setComSocket(outbound);
            store.node("client", false).setComSocket(inbound);
        }
        void drain() {
            for (int i = 0; i < 1000; i++) {
                caller.run(); store.run();
                if (frames.isEmpty()) return;
                frames.removeFirst().run();
            }
            fail("Aggregate transport did not quiesce");
        }
        @Override public void close() { outbound.release(); inbound.release(); caller.close(); store.close(); }
    }
    private void failed(List<AsyncResult<ScalarAggregateResult>> replies, AggregateException.Code code) {
        assertEquals(1, replies.size()); assertTrue(replies.getFirst().failed());
        assertEquals(code, assertInstanceOf(AggregateException.class, replies.getFirst().cause()).getCode());
    }

    @Test void allThreeCountsCrossProductionFramingWithOnlyScalarResponses() {
        try (var n = new Network()) {
            String secret = "private-person-and-row";
            n.store.cache.putLocal("a", new JsonObject().put("personId", secret));
            n.store.cache.putLocal("b", new JsonObject().put("personId", secret));
            n.store.cache.putLocal("c", new JsonObject().put("personId", "another"));
            n.store.cache.putLocal("d", new JsonObject().put("personId", null));
            // A second replica or a metadata client's local data must not add to the result.
            n.caller.node("other-replica", false);
            n.caller.cache.store().put("extra", new JsonObject().put("personId", "wrong-local"));
            var queries = List.of(CacheQuery.all().count(), CacheQuery.all().count("personId"), CacheQuery.all().countDistinct("personId"));
            long[] expected = {4, 3, 2};
            for (int i = 0; i < queries.size(); i++) {
                var replies = new ArrayList<AsyncResult<ScalarAggregateResult>>();
                n.caller.cache.aggregate(queries.get(i), new AggregateOptions(), replies::add); n.drain();
                assertEquals(1, replies.size()); assertTrue(replies.getFirst().succeeded(), () -> String.valueOf(replies.getFirst().cause()));
                assertEquals(expected[i], replies.getFirst().result().getValue());
                assertEquals("primary", replies.getFirst().result().evaluatedNodeId());
                AbstractInteractMessage wire = n.outbound.received.getLast();
                assertEquals(TcpMessageCode.TCP_COM_CACHE_AGGREGATE_REPLY, wire.getCode());
                Buffer payload = wire.getPayload();
                try {
                    String json = payload.toString();
                    assertFalse(json.contains(secret)); assertFalse(json.contains("entries")); assertFalse(json.contains("personId"));
                    assertFalse(json.contains("totalInStore")); assertTrue(payload.length() < 2048);
                } finally { payload.release(); }
            }
            assertEquals(0, n.spi.pending());
            assertTrue(n.caller.cache.getRemoteQueue().isEmpty()); assertTrue(n.store.cache.getRemoteQueue().isEmpty());
        }
    }

    @Test void receiverAppliesItsOwnCeilingsAndDoesNotReturnAPartialNumber() {
        try (var n = new Network()) {
            n.store.context.getAppRookConfig().setCacheAggregateLimits(new AggregateLimits().setMaxScannedEntries(1));
            n.store.cache.putLocal("a", "a"); n.store.cache.putLocal("b", "b");
            var replies = new ArrayList<AsyncResult<ScalarAggregateResult>>();
            n.caller.cache.aggregate(CacheQuery.all().count(), new AggregateOptions()
                    .setLimits(new AggregateLimits().setMaxScannedEntries(Long.MAX_VALUE)), replies::add);
            n.drain(); failed(replies, SCAN_LIMIT); assertEquals(0, n.spi.pending());
            assertNull(replies.getFirst().result());
        }
    }

    @Test void unsupportedMalformedAndNonStoreRequestsFailWithoutRowFallback() {
        try (var n = new Network()) {
            for (String json : List.of("{}", "{\"protocolVersion\":2,\"cacheName\":\"data\",\"targetNodeId\":\"primary\","
                    + "\"requirePrimary\":true,\"query\":{},\"limits\":{}}", "{\"private-malformed-value\":")) {
                Buffer body = Buffer.buffer(json);
                var replies = new ArrayList<AbstractInteractMessage>();
                try {
                    n.spi.send(n.caller.cluster.getNodeById("primary"), new TCPMessage(body)
                            .setCode(TcpMessageCode.TCP_COM_CACHE_AGGREGATE), replies::add);
                } finally { body.release(); }
                n.drain(); assertEquals(1, replies.size()); assertTrue(replies.getFirst().failed());
                assertInstanceOf(AggregateException.class, replies.getFirst().cause());
                assertFalse(replies.getFirst().cause().getMessage().contains("private-malformed-value"));
            }
            n.store.storeNode = false;
            var replies = new ArrayList<AsyncResult<ScalarAggregateResult>>();
            n.caller.cache.aggregate(CacheQuery.all().count(), new AggregateOptions(), replies::add); n.drain(); failed(replies, NOT_STORE);
        }
    }

    @Test void lateAndDuplicateRepliesCannotCompleteAgainAfterTimeout() {
        try (var n = new Network()) {
            var replies = new ArrayList<AsyncResult<ScalarAggregateResult>>();
            n.caller.cache.aggregate(CacheQuery.all().count(), new AggregateOptions(), replies::add);
            n.spi.timeoutPending(); n.drain();
            assertEquals(1, replies.size()); assertInstanceOf(TimeoutException.class, replies.getFirst().cause());
            AbstractInteractMessage late = n.outbound.received.getLast();
            n.spi.getMessageReceiveHandler().handle(late);
            assertEquals(1, replies.size()); assertEquals(0, n.spi.pending());
        }
    }

    @Test void rowQueriesStillReturnEntriesAndMinMaxWhileScalarQueriesAreRejectedThere() {
        try (var n = new Network()) {
            n.store.cache.putLocal("a", new JsonObject().put("age", 10));
            n.store.cache.putLocal("b", new JsonObject().put("age", 20));
            var rows = new ArrayList<AsyncResult<EvalResult<Object>>>();
            n.caller.cache.query(CacheQuery.all().minBy("age"), rows::add); n.drain();
            assertTrue(rows.getFirst().succeeded()); assertEquals("a", rows.getFirst().result().getEntries().getFirst().getKey());
            rows.clear(); n.caller.cache.query(CacheQuery.all().maxBy("age"), rows::add); n.drain();
            assertEquals("b", rows.getFirst().result().getEntries().getFirst().getKey());
            rows.clear(); n.caller.cache.query(CacheQuery.all().count(), rows::add); n.drain();
            assertEquals(1, rows.size()); assertTrue(rows.getFirst().failed());
            assertEquals(2, n.store.cache.store().size());
        }
    }

    @Test void explicitTargetDoesNotSumReplicasAndUnavailablePrimaryDoesNotFallBack() {
        try (var n = new Network()) {
            n.store.cache.putLocal("a", "a");
            n.caller.cache.setPrimaryNodeId("unavailable");
            var replies = new ArrayList<AsyncResult<ScalarAggregateResult>>();
            n.caller.cache.aggregate(CacheQuery.all().count(), new AggregateOptions(), replies::add); failed(replies, NO_TARGET);
            replies.clear();
            n.caller.cache.aggregate(CacheQuery.all().count(), new AggregateOptions().setTargetNodeId("primary"), replies::add);
            n.drain(); assertEquals(1, replies.size()); assertTrue(replies.getFirst().succeeded());
            assertEquals(1, replies.getFirst().result().getValue());
        }
    }

    @Test void obsoleteConnectionIsRejectedAndClientReleasesInvalidReplyPayload() {
        try (var n = new Network()) {
            n.store.cluster.getNodeById("client").setComSocket(n.store.socket());
            var replies = new ArrayList<AsyncResult<ScalarAggregateResult>>();
            n.caller.cache.aggregate(CacheQuery.all().count(), new AggregateOptions(), replies::add); n.drain(); failed(replies, STALE_TARGET);
            n.store.cluster.getNodeById("client").setComSocket(n.inbound);
            replies.clear(); n.caller.cache.aggregate(CacheQuery.all().count(), new AggregateOptions(), replies::add);
            Buffer payload = Buffer.buffer(io.netty.buffer.Unpooled.copiedBuffer("{\"entries\":[\"private-row\"]}",
                    java.nio.charset.StandardCharsets.UTF_8));
            TCPMessage invalid = new TCPMessage() { @Override public Buffer getPayload() { return payload; } };
            invalid.setId(n.spi.pendingId()); invalid.setNodeId("primary").setCode(TcpMessageCode.TCP_COM_CACHE_AGGREGATE_REPLY);
            invalid.setStatus(com.approok.core.type.AsyncMessageStatus.SUCCEEDED); invalid.setSocket(n.outbound);
            n.spi.getMessageReceiveHandler().handle(invalid);
            assertEquals(0, payload.byteBuf().refCnt()); failed(replies, INVALID_RESPONSE);
            n.drain(); assertEquals(1, replies.size());
        }
    }
}
