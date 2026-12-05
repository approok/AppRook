package com.approok.cache;

import com.approok.cache.query.expr.CacheQuery;
import com.approok.core.Context;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.socket.spi.CommunicationSpi;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.type.CacheEventType;
import com.approok.core.type.CacheMode;
import com.approok.core.type.QueueCapacityMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.Serializable;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static com.approok.cache.query.expr.Q.key;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

class CacheOperationTransportTest {
    @TempDir Path directory;
    record Value(String text, int number) implements Serializable {}

    /** Real SPI, encoding, framing and handlers, with deterministic in-memory delivery. */
    private static final class Network implements AutoCloseable {
        final List<ReplicationFixture> nodes;
        final Deque<Runnable> frames = new ArrayDeque<>();
        final List<CacheHandoffTransportTest.Link> links = new ArrayList<>();

        Network(ReplicationFixture... fixtures) {
            nodes = List.of(fixtures);
            Set<String> stores = new HashSet<>();
            for (var node : nodes) {
                if (node.storeNode) stores.add(node.context.id());
                node.cluster.setCommunicationSpi(new CommunicationSpi(node.context, node.cluster, new CommunicationSpiConfig()));
            }
            for (var node : nodes) node.storeNodeIds = stores;
            for (int i = 0; i < nodes.size(); i++) for (int j = i + 1; j < nodes.size(); j++) {
                var a = nodes.get(i); var b = nodes.get(j);
                var ab = new CacheHandoffTransportTest.Link(a, frames);
                var ba = new CacheHandoffTransportTest.Link(b, frames);
                ab.peer = ba; ba.peer = ab; links.add(ab); links.add(ba);
                var atA = a.node(b.context.id(), false); atA.setComSocket(ab);
                atA.setCacheReplicationIdentity(b.context.getCacheReplicationIdentity());
                var atB = b.node(a.context.id(), false); atB.setComSocket(ba);
                atB.setCacheReplicationIdentity(a.context.getCacheReplicationIdentity());
            }
        }

        void drain() {
            for (int i = 0; i < 2000; i++) {
                nodes.forEach(ReplicationFixture::run);
                if (frames.isEmpty()) return;
                frames.removeFirst().run();
            }
            fail("Cache transport did not quiesce");
        }

        @Override public void close() { links.forEach(CacheHandoffTransportTest.Link::release); }
    }

    private static Map<Object, Object> entries(List<Map.Entry<Object, Object>> entries) {
        Map<Object, Object> result = new HashMap<>();
        entries.forEach(entry -> result.put(entry.getKey(), entry.getValue()));
        return result;
    }

    private static <T> void success(Future<T> result, T expected) {
        assertTrue(result.succeeded(), () -> String.valueOf(result.cause()));
        assertEquals(expected, result.result());
    }

    @Test void localOperationsKeepReturnValuesAndNeverUseNetworkOrRequireSerializableValues() {
        try (var local = new ReplicationFixture("primary", 64); var remote = new ReplicationFixture("replica", 64);
             var network = new Network(local, remote)) {
            local.cache.config.setCacheMode(CacheMode.LOCAL);
            Object first = new Object(); Object second = new Object();
            success(local.cache.put(42L, first), null);
            assertSame(first, local.cache.get(42L)); assertNull(local.cache.get("missing"));
            success(local.cache.put(42L, second), first);
            List<AsyncResult<List<Map.Entry<Object, Object>>>> replies = new ArrayList<>();
            local.cache.getAll(replies::add);
            assertEquals(1, replies.size()); assertTrue(replies.getFirst().succeeded());
            assertSame(second, entries(replies.getFirst().result()).get(42L));
            success(local.cache.remove(key().eq(42L).end()), List.of(42L));
            success(local.cache.remove(key().eq(42L).end()), List.of());
            replies.clear(); local.cache.getAll(replies::add);
            assertEquals(List.of(), replies.getFirst().result()); assertNull(local.cache.get(42L));
            assertTrue(network.frames.isEmpty()); assertTrue(remote.cache.store().isEmpty());
            assertTrue(local.cache.getRemoteQueue().isEmpty());
        }
    }

    @Test void localAcceptNewEvictsOnlyOneExactKeyAndKeepsUpdates() {
        for (CacheMode mode : List.of(CacheMode.LOCAL, CacheMode.REPLICATED)) {
            try (var node = new ReplicationFixture()) {
                var queue = new QueueCache<String>(mode == CacheMode.LOCAL ? node.cluster : null, node.context);
                queue.config = new QueueCacheConfig<String>("queue", QueueCapacityMode.ACCEPT_NEW, 2).setCacheMode(mode);
                queue.setName(queue.config.getName());
                queue.setPrimaryNodeId("primary");
                node.caching.addCache(queue);
                var evicted = new ArrayList<Object>();
                queue.addEntryUpdateListeners((type, key, oldValue, newValue) -> {
                    if (type == CacheEventType.REMOVED) evicted.add(key);
                });

                success(queue.putVal(7, "original"), null);
                success(queue.putVal("7", "second"), null);
                var updated = queue.put(7, QueueEntry.create(100, "updated"));
                assertTrue(updated.succeeded(), () -> String.valueOf(updated.cause()));
                assertNotNull(updated.result());
                assertEquals("original", updated.result().getValue());
                assertTrue(evicted.isEmpty());
                assertTrue(queue.putVal(null, "invalid").failed());
                assertEquals(Set.of(7, "7"), queue.store().keySet());

                success(queue.putVal("third", "third"), null);
                assertEquals(Set.of(7, "third"), queue.store().keySet());
                assertEquals("updated", queue.getValue(7));
                assertEquals(List.of("7"), evicted);
                success(queue.putVal("fourth", "fourth"), null);
                assertEquals(Set.of("third", "fourth"), queue.store().keySet());
                assertEquals(List.of("7", 7), evicted);
            }
        }
    }

    @Test void nextReturnsAndRemovesTwoDifferentLocalJobsInFifoOrder() {
        try (var node = new ReplicationFixture()) {
            var created = new AtomicReference<QueueCache<String>>();
            node.caching.createOrGetQueueCache(new QueueCacheConfig<String>("jobs", QueueCapacityMode.ACCEPT_NEW, 2)
                    .setCacheMode(CacheMode.LOCAL), created::set);
            var jobs = created.get();
            assertNotNull(jobs);
            success(jobs.putVal("job-1", "shipping label"), null);
            success(jobs.putVal("job-2", "return label"), null);

            var first = jobs.next();
            var second = jobs.next();

            assertNotNull(first);
            assertNotNull(second);
            assertEquals("shipping label", first.getValue());
            assertEquals("return label", second.getValue());
            assertNull(jobs.getValue("job-1"));
            assertNull(jobs.getValue("job-2"));
            assertNull(jobs.next());
        }
    }

    @Test void nextRemovesOnlyTheSelectedLocalKeyAndNotifiesOnce() {
        try (var node = new ReplicationFixture()) {
            var jobs = queue(node, CacheMode.LOCAL, 2);
            var removedKeys = new ArrayList<Object>();
            jobs.addEntryUpdateListeners((type, key, oldValue, newValue) -> {
                if (type == CacheEventType.REMOVED) removedKeys.add(key);
            });
            success(jobs.putVal(7, "first"), null);
            success(jobs.putVal("7", "second"), null);

            assertEquals("first", jobs.next().getValue());
            assertNull(jobs.getValue(7));
            assertEquals("second", jobs.getValue("7"));
            assertEquals(List.of(7), removedKeys);

            assertEquals("second", jobs.next().getValue());
            assertFalse(jobs.hasEntry());
            assertEquals(List.of(7, "7"), removedKeys);
        }
    }

    @Test void getAllFromAClientReturnsTypedRemoteEntriesAndAnEmptyList() {
        try (var client = new ReplicationFixture("client", 64); var store = new ReplicationFixture("primary", 64)) {
            client.storeNode = false;
            try (var network = new Network(client, store)) {
                var value = new Value("remote", 7);
                store.cache.putLocal(42L, value); store.cache.putLocal("other", "text");
                client.cache.store().put("local-only", "must not be returned");
                List<AsyncResult<List<Map.Entry<Object, Object>>>> replies = new ArrayList<>();
                client.cache.getAll(replies::add); network.drain();
                assertEquals(1, replies.size()); assertTrue(replies.getFirst().succeeded(), () -> String.valueOf(replies.getFirst().cause()));
                assertEquals(Map.of(42L, value, "other", "text"), entries(replies.getFirst().result()));
                assertNull(client.cache.get(42L), "Synchronous get remains a local lookup");
                assertEquals("must not be returned", client.cache.get("local-only"));
                store.cache.clearLocal(); replies.clear();
                client.cache.getAll(replies::add); network.drain();
                assertEquals(1, replies.size()); assertTrue(replies.getFirst().succeeded());
                assertEquals(List.of(), replies.getFirst().result());
            }
        }
    }

    @Test void remotePutUpdateAndFilteredRemoveReachEveryStoreInBothDistributedModes() {
        for (CacheMode mode : List.of(CacheMode.REPLICATED, CacheMode.PARTITIONED)) {
            try (var client = new ReplicationFixture("client", 64); var primary = new ReplicationFixture("primary", 64);
                 var replica = new ReplicationFixture("replica", 64)) {
                client.storeNode = false;
                try (var network = new Network(client, primary, replica)) {
                    network.nodes.forEach(node -> node.cache.config.setCacheMode(mode));
                    Value initial = new Value("first", 1); Value updated = new Value("second", 2);
                    var put = client.cache.put("target", initial);
                    AtomicInteger callbacks = new AtomicInteger(); put.onComplete(reply -> callbacks.incrementAndGet());
                    assertFalse(put.isComplated()); network.drain(); success(put, initial); assertEquals(1, callbacks.get());
                    assertEquals(initial, primary.cache.get("target")); assertEquals(initial, replica.cache.get("target"));
                    var update = client.cache.put("target", updated); network.drain(); success(update, updated);
                    assertEquals(updated, primary.cache.get("target")); assertEquals(updated, replica.cache.get("target"));
                    var keep = primary.cache.put("keep", "untouched"); network.drain(); success(keep, "untouched");
                    var remove = client.cache.remove(key().eq("target").end());
                    callbacks.set(0); remove.onComplete(reply -> callbacks.incrementAndGet());
                    assertFalse(remove.isComplated()); network.drain(); success(remove, List.of("target"));
                    assertEquals(1, callbacks.get());
                    assertEquals(Map.of("keep", "untouched"), primary.cache.store());
                    assertEquals(Map.of("keep", "untouched"), replica.cache.store(), "Remote remove must reach replicas");
                    var missing = client.cache.remove(key().eq("missing").end()); network.drain(); success(missing, List.of());
                    assertTrue(client.cache.store().isEmpty()); assertTrue(primary.cache.getRemoteQueue().isEmpty());
                }
            }
        }
    }

    @Test void replicaInitiatedRemoveAlsoRemovesOtherCopies() {
        try (var primary = new ReplicationFixture("primary", 64); var replica = new ReplicationFixture("replica", 64);
             var network = new Network(primary, replica)) {
            var put = primary.cache.put("k", "value"); network.drain(); success(put, "value");
            var remove = replica.cache.remove(key().eq("k").end()); network.drain();
            success(remove, List.of("k")); assertNull(primary.cache.get("k")); assertNull(replica.cache.get("k"));
        }
    }

    @Test void routedReadAndWriteRatesCountOnlyTheOriginatingCalls() {
        for (CacheMode mode : List.of(CacheMode.REPLICATED, CacheMode.PARTITIONED)) {
            try (var client = new ReplicationFixture("client", 64); var primary = new ReplicationFixture("primary", 64);
                    var replica = new ReplicationFixture("replica", 64)) {
                client.storeNode = false;
                var callerRate = new CacheActivity(0);
                var primaryRate = new CacheActivity(0);
                var replicaRate = new CacheActivity(0);
                client.cache.observeActivity(callerRate);
                primary.cache.observeActivity(primaryRate);
                replica.cache.observeActivity(replicaRate);
                try (var network = new Network(client, primary, replica)) {
                    network.nodes.forEach(node -> node.cache.config.setCacheMode(mode));
                    var put = client.cache.put("a", "one");
                    var putSecond = client.cache.put("b", "two");
                    network.drain();
                    success(put, "one");
                    success(putSecond, "two");
                    var rows = new ArrayList<AsyncResult<List<Map.Entry<Object, Object>>>>();
                    client.cache.getAll(rows::add); network.drain();
                    assertEquals(2, rows.getFirst().result().size());
                    client.cache.query(CacheQuery.all(), result -> assertEquals(2, result.result().getEntries().size()));
                    network.drain();
                    assertNull(client.cache.get("missing"));
                    var removal = client.cache.remove(CacheQuery.all()); network.drain();
                    assertEquals(2, removal.result().size());
                    assertEquals(new CacheActivity.Window(1_000_000_000, 3, 3), callerRate.sample(1_000_000_000));
                    assertEquals(new CacheActivity.Window(1_000_000_000, 0, 0), primaryRate.sample(1_000_000_000));
                    assertEquals(new CacheActivity.Window(1_000_000_000, 0, 0), replicaRate.sample(1_000_000_000));
                    assertTrue(primary.cache.store().isEmpty() && replica.cache.store().isEmpty());
                }
            }
        }
    }

    @Test void replicationRetryDoesNotIncrementTheOriginOrReplicaAgain() {
        try (var primary = new ReplicationFixture("primary", 64); var replica = new ReplicationFixture("replica", 64)) {
            var origin = new CacheActivity(0);
            var peer = new CacheActivity(0);
            primary.cache.observeActivity(origin);
            replica.cache.observeActivity(peer);
            primary.node("replica", true);
            var result = primary.cache.put("retry", "one logical put");
            primary.run();
            assertTrue(primary.apply(0, replica).succeeded());
            primary.fail(0, new IllegalStateException("reply lost after apply"));
            primary.nextTimer();
            assertTrue(primary.apply(1, replica).succeeded());
            primary.ack(1);
            success(result, "one logical put");
            assertEquals(new CacheActivity.Window(1_000_000_000, 0, 1), origin.sample(1_000_000_000));
            assertEquals(new CacheActivity.Window(1_000_000_000, 0, 0), peer.sample(1_000_000_000));
        }
    }

    @Test void queueRatesCountAcceptedRecordsAndDistinctRemovedKeysAtTheCaller() {
        try (var local = new ReplicationFixture("local", 64)) {
            var queue = queue(local, CacheMode.LOCAL, 2);
            var activity = new CacheActivity(0);
            queue.observeQueueActivity(activity);
            assertTrue(queue.putVal("one", "value").succeeded());
            assertTrue(queue.put("two", QueueEntry.create(1, "value")).succeeded());
            assertNull(queue.putVal("full", "value"));
            assertEquals(0, queue.remove(key().eq("missing").end()).result().size());
            assertEquals(2, queue.remove(CacheQuery.all()).result().size());
            assertEquals(new CacheActivity.Window(1_000_000_000, 2, 2), activity.sample(1_000_000_000));
            queue.putValEvictingOldestLocal("one", "value");
            queue.putValEvictingOldestLocal("two", "value");
            assertEquals(1, queue.putValEvictingOldestLocal("three", "value"));
            queue.clear();
            assertEquals(new CacheActivity.Window(1_000_000_000, 0, 3), activity.sample(2_000_000_000));
        }
        try (var client = new ReplicationFixture("client", 64); var primary = new ReplicationFixture("primary", 64);
                var replica = new ReplicationFixture("replica", 64)) {
            client.storeNode = false;
            var caller = queue(client, CacheMode.REPLICATED, 5);
            var primaryQueue = queue(primary, CacheMode.REPLICATED, 5);
            var replicaQueue = queue(replica, CacheMode.REPLICATED, 5);
            var callerRate = new CacheActivity(0);
            var primaryRate = new CacheActivity(0);
            var replicaRate = new CacheActivity(0);
            caller.observeQueueActivity(callerRate);
            primaryQueue.observeQueueActivity(primaryRate);
            replicaQueue.observeQueueActivity(replicaRate);
            try (var network = new Network(client, primary, replica)) {
                var one = caller.putVal("one", "value");
                var two = caller.putVal("two", "value");
                network.drain();
                assertTrue(one.succeeded() && two.succeeded());
                assertEquals(2, primaryQueue.store().size());
                assertEquals(2, replicaQueue.store().size());
                var removed = caller.remove(CacheQuery.all());
                network.drain();
                assertEquals(Set.of("one", "two"), new HashSet<>(removed.result()));
                assertEquals(new CacheActivity.Window(1_000_000_000, 2, 2), callerRate.sample(1_000_000_000));
                assertEquals(new CacheActivity.Window(1_000_000_000, 0, 0), primaryRate.sample(1_000_000_000));
                assertEquals(new CacheActivity.Window(1_000_000_000, 0, 0), replicaRate.sample(1_000_000_000));
            }
        }
    }

    private static QueueCache<String> queue(ReplicationFixture node, CacheMode mode, int capacity) {
        var queue = new QueueCache<String>(node.cluster, node.context);
        queue.config = new QueueCacheConfig<String>("data", QueueCapacityMode.HOLD_EXISTING, capacity).setCacheMode(mode);
        queue.setName("data");
        queue.setPrimaryNodeId("primary");
        node.caching.getCaches().put(queue.getName(), queue);
        return queue;
    }

    @Test void queueEnqueueRateRequiresAnEligibleStandaloneStoreEvenWhenTheLegacyFutureSucceeds() {
        var runtime = new AppRookConfig();
        runtime.setContextThreadCount(1);
        runtime.setWorkerThreadCount(1);
        var registry = new AtomicReference<Caching>();
        var context = new Context(runtime) {
            @Override public Caching caching() { return registry.get(); }
        };
        context.setId("standalone");
        context.setName("standalone");
        registry.set(new Caching(context));
        try {
            var queue = new QueueCache<String>(null, context);
            queue.config = new QueueCacheConfig<>("data", QueueCapacityMode.HOLD_EXISTING, 3);
            queue.config.setCacheMode(CacheMode.REPLICATED);
            queue.config.setCacheGroup(CacheGroup.nodeName("another-node"));
            queue.setName("data");
            var meter = new CacheActivity(0);
            queue.observeQueueActivity(meter);
            success(queue.putVal("unavailable", "outside the group"), null);
            assertTrue(queue.store().isEmpty());
            assertEquals(new CacheActivity.Window(1_000_000_000, 0, 0), meter.sample(1_000_000_000));

            queue.config.setCacheGroup(CacheGroup.nodeName("standalone"));
            success(queue.putVal("available", "in group"), null);
            assertEquals(1, queue.store().size());
            assertEquals(new CacheActivity.Window(1_000_000_000, 0, 1), meter.sample(2_000_000_000));
        } finally {
            registry.get().closeReplication();
            context.getContextEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
            context.getWorkerEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
        }
    }

    @Test void noStoreNodeIsReportedByGetAllAndWritesWithoutSuccessfulDataLoss() {
        try (var node = new ReplicationFixture("primary", 64)) {
            node.storeNode = false; node.storeNodeIds = Set.of();
            List<AsyncResult<List<Map.Entry<Object, Object>>>> replies = new ArrayList<>();
            node.cache.getAll(replies::add);
            assertEquals(1, replies.size()); assertInstanceOf(NoStoreNodeException.class, replies.getFirst().cause());
            assertInstanceOf(NoStoreNodeException.class, node.cache.put("k", "value").cause());
            assertInstanceOf(NoStoreNodeException.class, node.cache.remove(CacheQuery.all()).cause());
            assertTrue(node.cache.store().isEmpty()); assertTrue(node.cache.getRemoteQueue().isEmpty());
        }
    }

    @Test void remoteMissingCacheFailsGetAllPutAndRemoveExactlyOnce() {
        try (var client = new ReplicationFixture("client", 64); var store = new ReplicationFixture("primary", 64)) {
            client.storeNode = false;
            try (var network = new Network(client, store)) {
                store.caching.getCaches().remove("data");
                List<AsyncResult<List<Map.Entry<Object, Object>>>> reads = new ArrayList<>();
                client.cache.getAll(reads::add); network.drain();
                assertEquals(1, reads.size()); assertTrue(reads.getFirst().failed()); assertNotNull(reads.getFirst().cause());
                var put = client.cache.put("k", "value"); var remove = client.cache.remove(CacheQuery.all());
                AtomicInteger callbacks = new AtomicInteger();
                put.onComplete(reply -> callbacks.incrementAndGet()); remove.onComplete(reply -> callbacks.incrementAndGet());
                network.drain(); assertTrue(put.failed()); assertTrue(remove.failed()); assertEquals(2, callbacks.get());
                assertTrue(store.cache.store().isEmpty());
            }
        }
    }

    @Test void primaryWithoutAnyStoreRejectsClientMutations() {
        try (var client = new ReplicationFixture("client", 64); var primary = new ReplicationFixture("primary", 64)) {
            client.storeNode = false; primary.storeNode = false;
            try (var network = new Network(client, primary)) {
                var put = client.cache.put("k", "value"); var remove = client.cache.remove(CacheQuery.all());
                network.drain();
                assertTrue(put.failed()); assertTrue(remove.failed());
                assertTrue(primary.cache.store().isEmpty()); assertTrue(primary.cache.getRemoteQueue().isEmpty());
            }
        }
    }

    @Test void primaryOutsideTheStoreGroupStillRoutesClientReadsAndMutationsToTheStore() {
        try (var client = new ReplicationFixture("client", 64); var primary = new ReplicationFixture("primary", 64);
             var store = new ReplicationFixture("replica", 64)) {
            client.storeNode = false; primary.storeNode = false;
            try (var network = new Network(client, primary, store)) {
                network.nodes.forEach(node -> node.cache.config.setCacheMode(CacheMode.PARTITIONED));
                var put = client.cache.put("k", "remote"); network.drain(); success(put, "remote");
                assertNull(primary.cache.get("k")); assertEquals("remote", store.cache.get("k"));
                List<AsyncResult<List<Map.Entry<Object, Object>>>> reads = new ArrayList<>();
                client.cache.getAll(reads::add); network.drain();
                assertEquals(1, reads.size()); assertTrue(reads.getFirst().succeeded());
                assertEquals(Map.of("k", "remote"), entries(reads.getFirst().result()));
                var remove = client.cache.remove(key().eq("k").end()); network.drain(); success(remove, List.of("k"));
                assertNull(store.cache.get("k")); assertTrue(primary.cache.getRemoteQueue().isEmpty());
            }
        }
    }

    @Test void nullKeysAndValuesFailBeforeEvenAnOfflineWriteIsEnqueued() {
        try (var primary = new ReplicationFixture("primary", 64)) {
            primary.storeNode = false; primary.storeNodeIds = Set.of("offline"); primary.node("offline", false);
            assertTrue(primary.cache.put(null, "value").failed());
            assertTrue(primary.cache.put("k", null).failed());
            assertTrue(primary.cache.getRemoteQueue().isEmpty()); assertTrue(primary.cache.store().isEmpty());
        }
    }

    @Test void nullRemovalKeepsTheExistingMatchAllMeaningLocallyAndRemotely() {
        try (var primary = new ReplicationFixture("primary", 64); var replica = new ReplicationFixture("replica", 64);
             var network = new Network(primary, replica)) {
            var put = primary.cache.put("k", "value"); network.drain(); success(put, "value");
            var remove = replica.cache.remove(null); network.drain(); success(remove, List.of("k"));
            assertTrue(primary.cache.store().isEmpty()); assertTrue(replica.cache.store().isEmpty());
            primary.cache.config.setCacheMode(CacheMode.LOCAL);
            success(primary.cache.put("k", "local"), null);
            success(primary.cache.remove(null), List.of("k"));
        }
    }

    @Test void forwardedMutationsReportReplicaFailureOnceInsteadOfAcknowledgingEarly() {
        for (boolean removeOperation : List.of(false, true)) {
            try (var client = new ReplicationFixture("client", 64); var primary = new ReplicationFixture("primary", 64);
                 var replica = new ReplicationFixture("replica", 64)) {
                client.storeNode = false;
                try (var network = new Network(client, primary, replica)) {
                    primary.cache.getConfig().getReplication().setMaxAttempts(1);
                    primary.cache.putLocal("k", "value");
                    replica.caching.getCaches().remove("data");
                    Future<?> result = removeOperation ? client.cache.remove(key().eq("k").end()) : client.cache.put("k", "updated");
                    AtomicInteger callbacks = new AtomicInteger(); result.onComplete(reply -> callbacks.incrementAndGet());
                    assertFalse(result.isComplated()); network.drain();
                    assertTrue(result.failed()); assertNotNull(result.cause()); assertEquals(1, callbacks.get());
                    assertEquals(1, primary.cache.getRemoteQueue().size());
                    assertTrue(primary.cache.getRemoteQueue().values().iterator().next().isBlocked());
                }
            }
        }
    }

    @Test void disconnectedPrimaryFailsReadsAndWritesWithoutChangingTheClient() {
        try (var client = new ReplicationFixture("client", 64)) {
            client.storeNode = false; client.storeNodeIds = Set.of("primary"); client.node("primary", false);
            List<AsyncResult<List<Map.Entry<Object, Object>>>> reads = new ArrayList<>();
            // Use the real SPI so an absent socket follows the production failure path.
            client.cluster.setCommunicationSpi(new CommunicationSpi(client.context, client.cluster, new CommunicationSpiConfig()));
            client.cache.getAll(reads::add);
            var put = client.cache.put("k", "value"); var remove = client.cache.remove(key().eq("k").end());
            client.run();
            assertEquals(1, reads.size()); assertTrue(reads.getFirst().failed());
            assertTrue(put.failed()); assertTrue(remove.failed());
            assertTrue(client.cache.store().isEmpty()); assertTrue(client.cache.getRemoteQueue().isEmpty());
        }
    }

    @Test void clientRemovalQueuedForAnOfflineReplicaSurvivesPrimaryRestart() {
        String identity;
        try (var replica = new ReplicationFixture("replica", 64, directory.resolve("replica"))) {
            identity = replica.context.getCacheReplicationIdentity();
            replica.cache.putLocal("remove", "old"); replica.cache.putLocal("keep", "value");
        }
        try (var client = new ReplicationFixture("client", 64);
             var primary = new ReplicationFixture("primary", 64, directory.resolve("primary"))) {
            client.storeNode = false;
            try (var network = new Network(client, primary)) {
                primary.cache.putLocal("remove", "old"); primary.cache.putLocal("keep", "value");
                primary.node("replica", false).setCacheReplicationIdentity(identity);
                primary.storeNodeIds.add("replica");
                var remove = client.cache.remove(key().eq("remove").end()); network.drain();
                success(remove, List.of("remove")); assertEquals(1, primary.cache.getRemoteQueue().size());
            }
        }
        try (var primary = new ReplicationFixture("primary", 64, directory.resolve("primary"));
             var replica = new ReplicationFixture("replica", 64, directory.resolve("replica"));
             var network = new Network(primary, replica)) {
            primary.ready(primary.cluster.getNodeById("replica")); network.drain();
            assertEquals(Map.of("keep", "value"), primary.cache.store());
            assertEquals(Map.of("keep", "value"), replica.cache.store());
            assertTrue(primary.cache.getRemoteQueue().isEmpty());
        }
    }
}
