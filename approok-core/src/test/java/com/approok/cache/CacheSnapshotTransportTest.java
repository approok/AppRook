package com.approok.cache;

import com.approok.cache.snapshot.*;
import com.approok.cache.query.aggregate.AggregateLimits;
import com.approok.cache.query.expr.CacheQuery;
import com.approok.core.async.*;
import com.approok.core.buffer.Buffer;
import com.approok.core.message.*;
import com.approok.core.socket.spi.*;
import com.approok.core.type.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.TimeoutException;
import static com.approok.cache.snapshot.SnapshotException.Code.*;
import static org.junit.jupiter.api.Assertions.*;

class CacheSnapshotTransportTest {
    private static final class Spi extends CommunicationSpi {
        Spi(ReplicationFixture fixture) { super(fixture.context, fixture.cluster, new CommunicationSpiConfig()); }
        void timeout() {
            for (var entry : new ArrayList<>(mRequestQueue.entrySet()))
                if (mRequestQueue.remove(entry.getKey(), entry.getValue()))
                    entry.getValue().handle(new TCPMessage(new TimeoutException("lost ACK")));
        }
        int pending() { return mRequestQueue.size(); }
        String pendingId() { return mRequestQueue.keySet().iterator().next(); }
    }
    private static final class Network implements AutoCloseable {
        final ReplicationFixture caller = new ReplicationFixture("client", 64);
        final ReplicationFixture store = new ReplicationFixture("primary", 64);
        final Deque<Runnable> frames = new ArrayDeque<>();
        CacheHandoffTransportTest.Link outbound, inbound;
        final List<CacheHandoffTransportTest.Link> links = new ArrayList<>();
        final Spi spi;
        Network() {
            caller.deterministicWorkers = true; store.deterministicWorkers = true;
            store.context.getAppRookConfig().getCacheSnapshotPolicy().setEnabled(true);
            spi = new Spi(caller); caller.cluster.setCommunicationSpi(spi);
            store.cluster.setCommunicationSpi(new Spi(store));
            connect();
        }
        void connect() {
            outbound = new CacheHandoffTransportTest.Link(caller, frames);
            inbound = new CacheHandoffTransportTest.Link(store, frames);
            links.add(outbound); links.add(inbound);
            // Register without bind/connect so native closeFuture listeners use a real event loop.
            caller.context.getContextEventLoopGroup().register(outbound).syncUninterruptibly();
            store.context.getContextEventLoopGroup().register(inbound).syncUninterruptibly();
            outbound.peer = inbound; inbound.peer = outbound;
            caller.node("primary", false).setComSocket(outbound); store.node("client", false).setComSocket(inbound);
        }
        void drain() {
            for (int step = 0; step < 1000; step++) {
                caller.run(); store.run(); if (frames.isEmpty()) return; frames.removeFirst().run();
            }
            fail("snapshot transport did not settle");
        }
        SnapshotTicket begin(String generation) {
            var future = caller.caching.snapshots().begin("company", "primary", null, generation); drain(); return ok(future);
        }
        ReadySnapshot publish(SnapshotTicket ticket) {
            var future = caller.caching.snapshots().publish(ticket, rows()); drain(); return ok(future);
        }
        void disconnectOwner() {
            inbound.close().syncUninterruptibly();
            inbound.eventLoop().submit(() -> { }).syncUninterruptibly(); // listeners have run, no polling/sleep
            assertTrue(inbound.closeFuture().isDone()); assertFalse(inbound.isActive());
        }
        @Override public void close() { links.forEach(CacheHandoffTransportTest.Link::release); caller.close(); store.close(); }
    }
    private static List<SnapshotRow> rows() {
        return List.of(new SnapshotRow("a", Map.of("personId", "private-person")),
            new SnapshotRow("b", Map.of("personId", "private-person")), new SnapshotRow("c", Map.of("personId", "P2")));
    }
    private static <T> T ok(AsyncResult<T> future) {
        assertTrue(future.succeeded(), () -> String.valueOf(future.cause())); return future.result();
    }
    private static void failed(AsyncResult<?> result, SnapshotException.Code code) {
        assertTrue(result.failed()); assertEquals(code, assertInstanceOf(SnapshotException.class, result.cause()).getCode());
    }

    @Test void remotePublicationCountsAndInvalidationUseActualViewAndNoOutbox() {
        try (var n = new Network()) {
            ReadySnapshot ready = n.publish(n.begin("g1"));
            assertFalse(n.caller.context.getAppRookConfig().getCacheSnapshotPolicy().isEnabled()); // routing doesn't require local storage
            var queries = List.of(CacheQuery.all().count(), CacheQuery.all().count("personId"), CacheQuery.all().countDistinct("personId"));
            long[] values = {3, 3, 2};
            for (int i = 0; i < queries.size(); i++) {
                var replies = new ArrayList<AsyncResult<SnapshotCount>>();
                n.caller.caching.snapshots().aggregate(ready, queries.get(i), new AggregateLimits(), replies::add); n.drain();
                assertEquals(1, replies.size()); SnapshotCount result = ok(replies.getFirst());
                assertEquals(values[i], result.value()); assertEquals(ready, result.snapshot());
                Buffer wire = n.outbound.received.getLast().getPayload();
                try { assertFalse(wire.toString().contains("private-person")); assertFalse(wire.toString().contains("entries")); }
                finally { wire.release(); }
            }
            var drop = n.caller.caching.snapshots().invalidate(ready.ticket()); n.drain(); ok(drop);
            assertEquals(0, n.store.caching.snapshots().accountedBytes()); assertEquals(0, n.spi.pending());
            assertTrue(n.store.cache.getRemoteQueue().isEmpty()); assertTrue(n.caller.cache.getRemoteQueue().isEmpty());
            assertTrue(n.store.cache.store().isEmpty());
        }
    }

    @Test void lostPublishAckNeverCompletesSuccessfullyOrEnablesOldGenerationFallback() {
        try (var n = new Network()) {
            SnapshotTicket ticket = n.begin("g1");
            var publication = n.caller.caching.snapshots().publish(ticket, rows());
            var results = new ArrayList<AsyncResult<ReadySnapshot>>(); publication.onComplete(results::add);
            n.frames.removeFirst().run(); n.store.run(); // installed; success ACK is still in network
            assertTrue(n.store.caching.snapshots().accountedBytes() > 0);
            n.spi.timeout(); n.drain();
            assertEquals(1, results.size()); assertInstanceOf(TimeoutException.class, results.getFirst().cause());
            assertNull(results.getFirst().result());
            var late = n.outbound.received.getLast(); n.spi.getMessageReceiveHandler().handle(late);
            assertEquals(1, results.size());
            var next = n.caller.caching.snapshots().begin("company", "primary", ticket, "g2"); n.drain();
            assertEquals(0, n.store.caching.snapshots().accountedBytes());
            var obsolete = n.caller.caching.snapshots().publish(ticket, rows()); n.drain(); failed(obsolete, STALE);
            ReadySnapshot fresh = n.publish(ok(next)); assertEquals("g2", fresh.ticket().generation());
        }
    }

    @Test void lostBeginAckCanBeRecoveredOrCancelledWithoutKnowingTheTicket() {
        try (var n = new Network()) {
            var service = n.caller.caching.snapshots();
            var original = service.begin("company", "primary", null, "g1");
            n.frames.removeFirst().run(); n.spi.timeout(); n.drain(); assertTrue(original.failed());
            assertEquals(1, n.store.caching.snapshots().slotCount());
            SnapshotTicket recovered = n.begin("g1");
            var cancel = service.cancelBegin("company", "primary", null, "g1"); n.drain(); ok(cancel);
            assertEquals(0, n.store.caching.snapshots().slotCount());
            var delayedPublish = service.publish(recovered, rows()); n.drain(); failed(delayedPublish, STALE);
            SnapshotTicket next = n.begin("g2");
            var oldCancel = service.cancelBegin("company", "primary", null, "g1"); n.drain(); failed(oldCancel, STALE);
            n.publish(next);
            // A never-applied begin is also safely cancelable; no slot/tombstone is created.
            var absent = service.cancelBegin("absent", "primary", null, "unused"); n.drain(); ok(absent);
            assertEquals(1, n.store.caching.snapshots().slotCount());
        }
    }

    @Test void ownerDisconnectAndTopologyReplacementCleanUnacknowledgedAndReadyViews() {
        try (var n = new Network()) {
            var pending = n.caller.caching.snapshots().begin("company", "primary", null, "g1");
            n.frames.removeFirst().run();
            assertEquals(1, n.store.caching.snapshots().slotCount());
            n.store.caching.getTopologyChangeHandler().topologyChanged(TopologyChangeEventType.NODE_LEFT, n.store.cluster.getNodeById("client"));
            assertEquals(0, n.store.caching.snapshots().slotCount()); n.drain();
            var obsolete = n.caller.caching.snapshots().publish(ok(pending), rows()); n.drain(); failed(obsolete, STALE);
            ReadySnapshot ready = n.publish(n.begin("g2"));
            n.store.cluster.getNodeById("client").setComSocket(n.store.socket());
            n.store.caching.snapshots().ownerChanged("client", n.store.cluster.getNodeById("client").getComSocket(), false);
            assertEquals(0, n.store.caching.snapshots().slotCount()); assertEquals(0, n.store.caching.snapshots().accountedBytes());
        }
        try (var n = new Network()) {
            n.publish(n.begin("g1"));
            n.disconnectOwner(); // native closeFuture, no discovery wait
            assertEquals(0, n.store.caching.snapshots().slotCount());
            assertEquals(0, n.store.caching.snapshots().accountedBytes());
        }
    }

    @Test void disconnectDuringQueuedDecodeCannotPublishAndFreesItsReservation() {
        try (var n = new Network()) {
            var ticket = n.begin("g1");
            var pending = n.caller.caching.snapshots().publish(ticket, rows()); n.frames.removeFirst().run();
            assertTrue(n.store.caching.snapshots().accountedBytes() > 0);
            n.disconnectOwner(); n.store.run();
            assertEquals(0, n.store.caching.snapshots().accountedBytes()); assertEquals(0, n.store.caching.snapshots().activePublications());
            assertEquals(0, n.store.caching.snapshots().slotCount());
            n.spi.timeout(); n.drain(); assertTrue(pending.failed());
        }
    }

    @Test void receiverLimitsAndWorkerFailuresCannotPublishPartialData() {
        try (var n = new Network()) {
            SnapshotTicket ticket = n.begin("g1");
            n.store.context.getAppRookConfig().getCacheSnapshotPolicy().setMaxRows(1);
            var rejected = n.caller.caching.snapshots().publish(ticket, rows()); n.drain(); failed(rejected, CAPACITY);
            assertEquals(0, n.store.caching.snapshots().accountedBytes());
            var guessed = new ArrayList<AsyncResult<SnapshotCount>>();
            n.caller.caching.snapshots().aggregate(new ReadySnapshot(ticket, "guess"), CacheQuery.all().count(), new AggregateLimits(), guessed::add);
            n.drain(); failed(guessed.getFirst(), NOT_READY);
            var reload = n.caller.caching.snapshots().begin("company", "primary", ticket, "g2"); n.drain();
            n.store.context.getAppRookConfig().getCacheSnapshotPolicy().setMaxRows(25_000);
            n.store.schedulingFailure = new IllegalStateException("reject worker");
            var scheduling = n.caller.caching.snapshots().publish(ok(reload), rows()); n.drain(); assertTrue(scheduling.failed());
            assertEquals(0, n.store.caching.snapshots().accountedBytes()); assertEquals(0, n.store.caching.snapshots().activePublications());
        }
    }

    @Test void obsoleteSocketCloseCannotRemoveTheReplacementOwnersGeneration() {
        try (var n = new Network()) {
            ReadySnapshot old = n.publish(n.begin("g1"));
            var oldSocket = n.inbound;
            n.connect();
            var next = n.caller.caching.snapshots().begin("company", "primary", old.ticket(), "g2"); n.drain();
            ReadySnapshot current = n.publish(ok(next));
            oldSocket.close().syncUninterruptibly(); oldSocket.eventLoop().submit(() -> { }).syncUninterruptibly();
            var replies = new ArrayList<AsyncResult<SnapshotCount>>();
            n.caller.caching.snapshots().aggregate(current, CacheQuery.all().count(), new AggregateLimits(), replies::add);
            n.drain(); assertEquals(3, ok(replies.getFirst()).value());
            assertEquals(1, n.store.caching.snapshots().slotCount());
        }
    }

    @Test void cancelBeforeDecodeReclaimsTheSlotButRetainsReservationUntilWorkerReleasesIt() {
        try (var n = new Network()) {
            SnapshotTicket ticket = n.begin("g1");
            var pending = n.caller.caching.snapshots().publish(ticket, rows()); n.frames.removeFirst().run();
            long reserved = n.store.caching.snapshots().accountedBytes(); assertTrue(reserved > 0);
            var cancelled = n.caller.caching.snapshots().cancelBegin("company", "primary", null, "g1");
            n.frames.removeFirst().run(); // cancel before decode worker, not after the publication
            assertEquals(0, n.store.caching.snapshots().slotCount());
            assertEquals(reserved, n.store.caching.snapshots().accountedBytes());
            n.drain(); ok(cancelled); failed(pending, STALE);
            assertEquals(0, n.store.caching.snapshots().accountedBytes()); assertEquals(0, n.store.caching.snapshots().activePublications());
        }
    }

    @Test void wrongSocketTargetAndForgedReplyAreRejectedWithoutFallback() {
        try (var n = new Network()) {
            var service = n.caller.caching.snapshots();
            failed(service.begin("company", "unknown", null, "g1"), NO_TARGET);
            n.store.cluster.getNodeById("client").setComSocket(n.store.socket());
            var stale = service.begin("company", "primary", null, "g1"); n.drain(); failed(stale, STALE);
            assertEquals(0, n.store.caching.snapshots().slotCount());
            n.store.cluster.getNodeById("client").setComSocket(n.inbound);
            var waiting = service.begin("company", "primary", null, "g1");
            Buffer owned = Buffer.buffer(io.netty.buffer.Unpooled.copiedBuffer("{\"entries\":[\"private\"]}", java.nio.charset.StandardCharsets.UTF_8));
            TCPMessage invalid = new TCPMessage() { @Override public Buffer getPayload() { return owned; } };
            invalid.setNodeId("primary").setCode(TcpMessageCode.TCP_COM_SNAPSHOT_CONTROL_REPLY); invalid.setId(n.spi.pendingId());
            invalid.setStatus(AsyncMessageStatus.SUCCEEDED); invalid.setSocket(n.outbound);
            n.spi.getMessageReceiveHandler().handle(invalid); failed(waiting, INVALID_RESPONSE); assertEquals(0, owned.byteBuf().refCnt());
            n.drain(); failed(waiting, INVALID_RESPONSE);
        }
    }
}
