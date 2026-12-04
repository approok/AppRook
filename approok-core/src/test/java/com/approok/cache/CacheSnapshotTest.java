package com.approok.cache;

import com.approok.cache.snapshot.*;
import com.approok.cache.query.aggregate.*;
import com.approok.cache.query.eval.ScalarAggregateEvaluator;
import com.approok.cache.query.expr.CacheQuery;
import com.approok.core.async.*;
import com.approok.core.buffer.Buffer;
import com.approok.core.message.TCPMessage;
import com.approok.core.type.TcpMessageCode;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.*;
import static com.approok.cache.query.expr.Q.*;
import static com.approok.cache.snapshot.SnapshotException.Code.*;
import static org.junit.jupiter.api.Assertions.*;

class CacheSnapshotTest {
    private ReplicationFixture fixture() {
        var node = new ReplicationFixture(); node.deterministicWorkers = true;
        node.context.getAppRookConfig().getCacheSnapshotPolicy().setEnabled(true); return node;
    }
    private SnapshotTicket begin(ReplicationFixture node, String scope) {
        return ok(node.caching.snapshots().begin(scope, "primary", null, "g1"));
    }
    private List<SnapshotRow> rows() {
        return List.of(new SnapshotRow("a", Map.of("personId", "P1")),
            new SnapshotRow("b", Map.of("personId", "P1")), new SnapshotRow("c", Map.of("personId", "P2")),
            new SnapshotRow("d", Collections.singletonMap("personId", null)), new SnapshotRow("e", Map.of()));
    }
    private <T> T ok(AsyncResult<T> result) {
        assertTrue(result.succeeded(), () -> String.valueOf(result.cause())); return result.result();
    }
    private void failWith(AsyncResult<?> result, SnapshotException.Code code) {
        assertTrue(result.failed()); assertEquals(code, assertInstanceOf(SnapshotException.class, result.cause()).getCode());
    }
    private ReadySnapshot publish(ReplicationFixture node, SnapshotTicket ticket, List<SnapshotRow> rows) {
        var future = node.caching.snapshots().publish(ticket, rows); node.run(); return ok(future);
    }
    private AsyncResult<SnapshotCount> count(ReplicationFixture node, ReadySnapshot ready, CacheQuery query) {
        var replies = new ArrayList<AsyncResult<SnapshotCount>>();
        node.caching.snapshots().aggregate(ready, query, new AggregateLimits(), replies::add); node.run();
        assertEquals(1, replies.size()); return replies.getFirst();
    }

    @Test void readyOnlyAndAllCountsDoNotChangeOrdinaryCaches() {
        try (var node = fixture()) {
            var service = node.caching.snapshots();
            node.cache.putLocal("ordinary", "keep");
            SnapshotTicket ticket = begin(node, "company");
            failWith(count(node, new ReadySnapshot(ticket, "forged"), CacheQuery.all().count()), NOT_READY);
            var pending = service.publish(ticket, rows());
            assertFalse(pending.succeeded()); assertFalse(pending.failed());
            failWith(service.publish(ticket, rows()), NOT_READY);
            node.run(); ReadySnapshot ready = ok(pending);
            assertEquals(5, ok(count(node, ready, CacheQuery.all().count())).value());
            assertEquals(3, ok(count(node, ready, CacheQuery.all().count("personId"))).value());
            assertEquals(2, ok(count(node, ready, CacheQuery.all().countDistinct("personId"))).value());
            assertEquals(0, ok(count(node, ready, val("personId").eq("absent").end().count())).value());
            failWith(count(node, new ReadySnapshot(ticket, "forged"), CacheQuery.all().count()), STALE);
            failWith(service.publish(ticket, rows()), NOT_READY);
            assertEquals(Map.of("ordinary", "keep"), node.cache.store());
            assertTrue(node.cache.getRemoteQueue().isEmpty()); assertNull(node.caching.getCache("company"));
            var empty = publish(node, begin(node, "empty"), List.of());
            assertEquals(0, ok(count(node, empty, CacheQuery.all().count())).value());
            ok(service.invalidate(empty.ticket()));
            failWith(count(node, empty, CacheQuery.all().count()), STALE);
        }
    }

    @Test void publishedRowsAndQueuedQueriesAreDeepFrozen() {
        try (var node = fixture()) {
            var nested = new HashMap<String, Object>(); nested.put("id", "P1");
            var values = new HashMap<String, Object>(); values.put("person", nested); values.put("tags", new ArrayList<>(List.of("one")));
            var source = new ArrayList<>(List.of(new SnapshotRow("a", values)));
            var published = node.caching.snapshots().publish(begin(node, "company"), source);
            nested.put("id", "changed"); values.clear(); source.clear(); node.run();
            ReadySnapshot ready = ok(published);
            CacheQuery query = val("person.id").eq("P1").end().count();
            var results = new ArrayList<AsyncResult<SnapshotCount>>();
            node.caching.snapshots().aggregate(ready, query, new AggregateLimits(), results::add);
            query.where(val("person.id").eq("changed")); node.cache.store().clear(); node.run();
            assertEquals(1, ok(results.getFirst()).value());
        }
    }

    @Test void stalePublishesAndInvalidationsCannotResurrectOrRemoveTheNewGeneration() {
        try (var node = fixture()) {
            var service = node.caching.snapshots(); SnapshotTicket first = begin(node, "company");
            var old = service.publish(first, rows());
            SnapshotTicket next = ok(service.begin("company", "primary", first, "g2"));
            failWith(service.begin("company", "primary", first, "g3"), STALE);
            failWith(service.invalidate(first), STALE); node.run(); failWith(old, STALE);
            assertEquals(0, service.accountedBytes()); assertEquals(0, service.activePublications());
            ReadySnapshot ready = publish(node, next, List.of());
            assertEquals(next, ok(service.begin("company", "primary", first, "g2"))); // lost BEGIN ACK retry
            assertEquals(0, ok(count(node, ready, CacheQuery.all().count())).value());
            SnapshotTicket reloading = ok(service.begin("company", "primary", next, "g3"));
            failWith(count(node, ready, CacheQuery.all().count()), STALE);
            node.schedulingFailure = new IllegalStateException("worker rejected");
            assertTrue(service.publish(reloading, rows()).failed());
            failWith(count(node, new ReadySnapshot(reloading, "unknown"), CacheQuery.all().count()), NOT_READY);
            failWith(count(node, ready, CacheQuery.all().count()), STALE);
            assertEquals(0, service.accountedBytes()); assertEquals(0, service.activePublications());
        }
    }

    @Test void simultaneousBeginHasOneWinnerAndReplayCannotInvalidateReady() throws Exception {
        try (var node = fixture()) {
            var service = node.caching.snapshots(); SnapshotTicket initial = begin(node, "company");
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                CyclicBarrier barrier = new CyclicBarrier(2);
                var a = pool.submit(() -> { barrier.await(); return service.begin("company", "primary", initial, "g2"); });
                var b = pool.submit(() -> { barrier.await(); return service.begin("company", "primary", initial, "g3"); });
                var replies = List.of(a.get(3, TimeUnit.SECONDS), b.get(3, TimeUnit.SECONDS));
                assertEquals(1, replies.stream().filter(AsyncResult::succeeded).count());
                var winner = replies.stream().filter(AsyncResult::succeeded).findFirst().orElseThrow().result();
                ReadySnapshot ready = publish(node, winner, rows());
                assertEquals(winner, ok(service.begin("company", "primary", initial, winner.generation())));
                assertEquals(5, ok(count(node, ready, CacheQuery.all().count())).value());
            } finally { pool.shutdownNow(); }
        }
    }

    @Test void capacityAccountsForPinnedOldViewsAndReleasesAfterStaleQuery() {
        try (var node = fixture()) {
            var service = node.caching.snapshots(); var policy = node.context.getAppRookConfig().getCacheSnapshotPolicy();
            policy.setMaxSnapshotBytes(4096).setMaxTotalBytes(12_000).setMaxSnapshots(1);
            ReadySnapshot ready = publish(node, begin(node, "company"), rows());
            long cost = service.accountedBytes(); assertTrue(cost > 0);
            failWith(service.begin("other", "primary", null, "g1"), CAPACITY);
            var replies = new ArrayList<AsyncResult<SnapshotCount>>();
            service.aggregate(ready, CacheQuery.all().count(), new AggregateLimits(), replies::add);
            SnapshotTicket next = ok(service.begin("company", "primary", ready.ticket(), "g2"));
            assertEquals(cost, service.accountedBytes()); // old scan still owns its immutable map
            int wireSize = SnapshotProtocol.encodePublish(next, List.of(), policy).length;
            policy.setMaxTotalBytes(4096 + 2L * wireSize);
            failWith(service.publish(next, List.of()), CAPACITY);
            node.run(); failWith(replies.getFirst(), STALE); assertEquals(0, service.accountedBytes());
            ReadySnapshot empty = publish(node, next, List.of());
            ok(service.invalidate(empty.ticket())); assertEquals(0, service.accountedBytes()); assertEquals(0, service.slotCount());
            assertNotEquals(next, begin(node, "company"));
            failWith(service.publish(next, rows()), STALE);
        }
    }

    @Test void perSnapshotRowsBytesAndDecodeConcurrencyAreBounded() {
        try (var node = fixture()) {
            var service = node.caching.snapshots(); var policy = node.context.getAppRookConfig().getCacheSnapshotPolicy();
            SnapshotTicket first = begin(node, "company"); SnapshotTicket second = begin(node, "other");
            policy.setMaxRows(1); failWith(service.publish(first, rows()), CAPACITY);
            policy.setMaxRows(25_000).setMaxSerializedBytes(400);
            failWith(service.publish(first, List.of(new SnapshotRow("a", Map.of("large", "x".repeat(500))))), CAPACITY);
            policy.setMaxSerializedBytes(16 * 1024 * 1024).setMaxSnapshotBytes(128);
            failWith(service.publish(first, rows()), CAPACITY);
            policy.setMaxSnapshotBytes(4096);
            var pending = service.publish(first, rows()); assertEquals(1, service.activePublications());
            failWith(service.publish(second, List.of()), BUSY); node.run(); ok(pending);
            publish(node, second, List.of()); assertEquals(0, service.activePublications());
            assertTrue(service.accountedBytes() <= policy.getMaxTotalBytes());
        }
    }

    @Test void restartEvenWithSameNodeIdCannotUseOldTicketsAndDefaultIsDisabled() {
        ReadySnapshot old;
        try (var first = fixture()) { old = publish(first, begin(first, "company"), rows()); }
        try (var next = fixture()) {
            failWith(count(next, old, CacheQuery.all().count()), STALE);
            failWith(next.caching.snapshots().publish(old.ticket(), rows()), STALE);
            failWith(next.caching.snapshots().begin("company", "primary", old.ticket(), "g2"), STALE);
            var newTicket = begin(next, "company"); assertNotEquals(old.ticket().incarnation(), newTicket.incarnation());
            publish(next, newTicket, List.of());
            next.caching.closeReplication(); failWith(next.caching.snapshots().invalidate(newTicket), CLOSED);
        }
        try (var disabled = new ReplicationFixture()) {
            failWith(disabled.caching.snapshots().begin("company", "primary", null, "g1"), DISABLED);
            disabled.cache.putLocal("a", "still works"); assertEquals("still works", disabled.cache.get("a"));
        }
    }

    @Test void generationChangeDuringScanFailsAndRetainedBudgetIsFreed() throws Exception {
        try (var node = fixture()) {
            CountDownLatch scanning = new CountDownLatch(1), proceed = new CountDownLatch(1), done = new CountDownLatch(1);
            var service = new CacheSnapshots(node.caching, (rows, query, limits, started) -> {
                scanning.countDown();
                try { if (!proceed.await(3, TimeUnit.SECONDS)) throw new AssertionError("test gate"); }
                catch (InterruptedException e) { throw new RuntimeException(e); }
                return new ScalarAggregateEvaluator().evaluate(rows, query, limits, started);
            });
            SnapshotTicket ticket = ok(service.begin("company", "primary", null, "g1"));
            var publication = service.publish(ticket, rows()); node.run(); ReadySnapshot ready = ok(publication);
            var replies = new CopyOnWriteArrayList<AsyncResult<SnapshotCount>>(); node.deterministicWorkers = false;
            service.aggregate(ready, CacheQuery.all().count(), new AggregateLimits(), r -> { replies.add(r); done.countDown(); });
            try {
                assertTrue(scanning.await(3, TimeUnit.SECONDS)); long retained = service.accountedBytes();
                ok(service.invalidate(ticket)); assertEquals(retained, service.accountedBytes());
            } finally { proceed.countDown(); }
            assertTrue(done.await(3, TimeUnit.SECONDS)); failWith(replies.getFirst(), STALE); assertEquals(0, service.accountedBytes());
            service.close();
        }
    }

    @Test void ordinaryAndSnapshotCountsShareAdmissionAndStoreScanPolicy() {
        try (var node = fixture()) {
            var ready = publish(node, begin(node, "company"), rows());
            node.context.getAppRookConfig().setCacheAggregateMaxConcurrent(1);
            var ordinary = new ArrayList<AsyncResult<ScalarAggregateResult>>();
            node.cache.aggregate(CacheQuery.all().count(), new AggregateOptions(), ordinary::add);
            var snapshot = new ArrayList<AsyncResult<SnapshotCount>>();
            node.caching.snapshots().aggregate(ready, CacheQuery.all().count(), new AggregateLimits(), snapshot::add);
            assertEquals(AggregateException.Code.BUSY, assertInstanceOf(AggregateException.class, snapshot.getFirst().cause()).getCode());
            node.run(); ok(ordinary.getFirst());
            node.context.getAppRookConfig().getCacheAggregateLimits().setMaxScannedEntries(1);
            assertEquals(AggregateException.Code.SCAN_LIMIT,
                assertInstanceOf(AggregateException.class, count(node, ready, CacheQuery.all().count()).cause()).getCode());
            ok(node.caching.snapshots().invalidate(ready.ticket())); assertEquals(0, node.caching.snapshots().accountedBytes());
        }
    }

    @Test void stoppingWhilePublicationIsQueuedCannotRestoreReadyAfterRestart() {
        SnapshotTicket old;
        try (var node = fixture()) {
            var service = node.caching.snapshots(); old = begin(node, "company");
            var pending = service.publish(old, rows());
            node.caching.closeReplication(); node.run(); failWith(pending, CLOSED);
            assertEquals(0, service.accountedBytes()); assertEquals(0, service.slotCount());
        }
        try (var restarted = fixture()) {
            var fresh = publish(restarted, begin(restarted, "company"), List.of());
            failWith(restarted.caching.snapshots().publish(old, rows()), STALE);
            assertEquals(0, ok(count(restarted, fresh, CacheQuery.all().count())).value());
        }
    }
}
