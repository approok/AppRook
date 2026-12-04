package com.approok.cache;

import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.Json;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.TCPMessage;
import com.approok.core.socket.spi.CommunicationSpi;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.type.AsyncMessageStatus;
import com.approok.core.type.CacheMode;
import com.approok.core.type.TcpMessageCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.file.StandardOpenOption.APPEND;
import static org.junit.jupiter.api.Assertions.*;

class PartitionPlacementTest {
    @TempDir Path directory;

    @Test void repeatedPublicationKeepsTheFirstLayoutAndRefusesIncompatibleRoutingConfiguration() {
        try (var fixture = new ReplicationFixture("primary", 64, directory)) {
            fixture.deterministicWorkers = true;
            var options = config(fixture);
            var first = fixture.caching.publishPartitionPlacement(options);
            var duplicate = fixture.caching.publishPartitionPlacement(options);
            completed(first);
            completed(duplicate);

            assertTrue(first.succeeded(), () -> String.valueOf(first.cause()));
            assertEquals(first.result(), duplicate.result());
            assertThrows(UnsupportedOperationException.class, () -> first.result().partitions().getFirst().clear());
            assertNull(fixture.caching.getCache("inventory"));
            options.getPartitioning().setPartitionCount(32);
            var incompatible = fixture.caching.publishPartitionPlacement(options);
            completed(incompatible);
            assertTrue(incompatible.failed());
            assertThrows(UnsupportedOperationException.class,
                    () -> fixture.caching.createOrGetCache(options, result -> fail("Unexpected cache activation")));
        }
    }

    @Test void restartDropsATornTailAndCompleteJournalCorruptionFailsClosed() throws Exception {
        PartitionPlacement committed;
        try (var fixture = new ReplicationFixture("primary", 64, directory)) {
            fixture.deterministicWorkers = true;
            committed = published(fixture);
        }
        Path journal;
        try (var files = Files.walk(directory)) {
            journal = files.filter(path -> path.toString().endsWith(".placement.wal")).findFirst().orElseThrow();
        }
        long bytes = Files.size(journal);
        Files.write(journal, new byte[]{1, 2, 3}, APPEND);
        try (var recovered = new ReplicationFixture("primary", 64, directory)) {
            recovered.deterministicWorkers = true;
            var result = recovered.caching.resolvePartitionPlacement(config(recovered));
            completed(result);
            assertEquals(committed, result.result());
            assertEquals(bytes, Files.size(journal));
        }
        byte[] corrupt = Files.readAllBytes(journal);
        corrupt[corrupt.length - 1] ^= 1;
        Files.write(journal, corrupt);
        try (var recovered = new ReplicationFixture("primary", 64, directory)) {
            recovered.deterministicWorkers = true;
            Future<PartitionPlacement> result = recovered.caching.publishPartitionPlacement(config(recovered));
            completed(result);
            assertTrue(result.failed());
            assertArrayEquals(corrupt, Files.readAllBytes(journal));
            assertThrows(IllegalStateException.class, () -> recovered.cache("inventory"));
        }
    }

    @Test void aTransferThatCannotFitInThePlacementWalFailsBeforeContactingStores() throws Exception {
        try (var fixture = new ReplicationFixture("primary", 64, directory)) {
            fixture.context.getWiLabsConfig().setCacheJournalMaxBytes(4096);
            var options = config(fixture);
            options.getPartitioning().setPartitionCount(36);
            var placement = completed(fixture.caching.publishPartitionPlacement(options));
            assertTrue(placement.succeeded(), () -> String.valueOf(placement.cause()));
            String target = placement.result().partitions().getFirst().getLast();
            Path wal;
            try (var files = Files.walk(directory)) {
                wal = files.filter(path -> path.toString().endsWith(".placement.wal")).findFirst().orElseThrow();
            }
            long before = Files.size(wal);
            var transfer = completed(fixture.caching.transferPartitionPrimary(options, 0, 1, target));
            assertTrue(transfer.failed());
            assertTrue(transfer.cause().getMessage().contains("disk capacity"), () -> String.valueOf(transfer.cause()));
            assertEquals(before, Files.size(wal));
            assertTrue(fixture.sent.isEmpty());
            assertEquals(placement.result(), completed(fixture.caching.resolvePartitionPlacement(options)).result());
        }
    }

    private static PartitionPlacement published(ReplicationFixture fixture) {
        var published = fixture.caching.publishPartitionPlacement(config(fixture));
        completed(published);
        assertTrue(published.succeeded(), () -> String.valueOf(published.cause()));
        return published.result();
    }

    private static CacheConfig<String> config(ReplicationFixture fixture) {
        var store = fixture.node("replica", false);
        store.setCacheReplicationIdentity("store-replica");
        return new CacheConfig<String>("inventory").setCacheMode(CacheMode.PARTITIONED)
                .setPartitioning(new PartitioningConfig().setEnabled(true).setPartitionCount(16).setMinStoreNodes(2)
                        .setLayoutAuthorityIdentity(fixture.context.getCacheReplicationIdentity()));
    }

    @Test void aLegacyJournalOwnsItsNameBeforeItIsRegisteredAfterRestart() {
        try (var first = new ReplicationFixture("primary", 64, directory)) {
            first.cache("inventory");
            assertTrue(completed(first.caching.publishPartitionPlacement(config(first))).failed());
        }
        try (var next = new ReplicationFixture("primary", 64, directory)) {
            assertNull(next.caching.getCache("inventory"));
            assertTrue(completed(next.caching.publishPartitionPlacement(config(next))).failed());
            assertNotNull(next.cache("inventory"));
        }
    }

    @Test void aCommittedPlacementExcludesLegacyMapsAndQueuesIncludingAfterRestart() {
        try (var first = new ReplicationFixture("primary", 64, directory)) {
            published(first);
            assertThrows(IllegalStateException.class, () -> first.cache("inventory"));
        }
        try (var next = new ReplicationFixture("primary", 64, directory)) {
            assertThrows(IllegalStateException.class, () -> next.caching.createOrGetQueueCache(
                    new QueueCacheConfig<>("inventory"), ignored -> fail("Queue must not open")));
            assertThrows(IllegalStateException.class, () -> next.caching.createOrGetCache(
                    new CacheConfig<>("inventory").setCacheMode(CacheMode.LOCAL), ignored -> fail("Map must not open")));
            assertTrue(completed(next.caching.resolvePartitionPlacement(config(next))).succeeded());
        }
    }

    @Test void racingLegacyRegistrationAndPublicationHaveExactlyOneWinner() throws Exception {
        try (var fixture = new ReplicationFixture("primary", 64, directory)) {
            for (int i = 0; i < 12; i++) {
                String name = "race-" + i;
                var config = config(fixture);
                config.setName(name);
                CountDownLatch start = new CountDownLatch(1);
                var legacy = CompletableFuture.supplyAsync(() -> {
                    try {
                        assertTrue(start.await(5, TimeUnit.SECONDS));
                        fixture.cache(name);
                        return true;
                    } catch (IllegalStateException occupied) { return false; }
                    catch (InterruptedException error) { throw new AssertionError(error); }
                });
                start.countDown();
                boolean placed = completed(fixture.caching.publishPartitionPlacement(config)).succeeded();
                assertNotEquals(legacy.get(5, TimeUnit.SECONDS), placed);
            }
        }
    }

    @Test void aBlockedPlacementDecodeLeavesWorkersFreeAndBoundsOutstandingAuthorityReads() throws Exception {
        try (var fixture = new ReplicationFixture("primary", 64, directory)) {
            var opts = config(fixture);
            var remote = fixture.cluster.getNodes().get("replica");
            opts.getPartitioning().setLayoutAuthorityIdentity(remote.getCacheReplicationIdentity());
            var owners = java.util.Collections.nCopies(16, java.util.List.of("primary", "replica"));
            var placement = new PartitionPlacement("inventory", remote.getCacheReplicationIdentity(), 1,
                    opts.getPartitioning().getKeyStrategy(), owners);
            CountDownLatch decoding = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            AtomicReference<Thread> decoder = new AtomicReference<>();
            Buffer json = Json.encodeToBuffer(placement);
            var reply = new TCPMessage(json) {
                @Override public Buffer getPayload() {
                    decoder.set(Thread.currentThread());
                    decoding.countDown();
                    try { assertTrue(release.await(5, TimeUnit.SECONDS)); }
                    catch (InterruptedException error) { throw new AssertionError(error); }
                    return super.getPayload();
                }
            };
            json.release();
            reply.setNodeId(remote.id()).setCode(TcpMessageCode.TCP_COM_CACHE_PLACEMENT_REPLY)
                    .setStatus(AsyncMessageStatus.SUCCEEDED);
            fixture.cluster.setCommunicationSpi(new CommunicationSpi(fixture.context, fixture.cluster, new CommunicationSpiConfig()) {
                @Override public void send(ClusterNode node, AbstractInteractMessage request, Handler<AbstractInteractMessage> handler) {
                    handler.handle(reply);
                }
            });
            var result = fixture.caching.resolvePartitionPlacement(opts);
            var requests = new ArrayList<Future<Buffer>>();
            try {
                assertTrue(decoding.await(5, TimeUnit.SECONDS));
                assertNotSame(Thread.currentThread(), decoder.get());
                var unrelated = new CountDownLatch(1);
                fixture.context.runOnWorker(ignored -> unrelated.countDown());
                assertTrue(unrelated.await(5, TimeUnit.SECONDS));
                Buffer name = Buffer.buffer("missing");
                try {
                    var request = new TCPMessage(name);
                    for (int i = 0; i < 40; i++) requests.add(fixture.caching.receivePartitionPlacement(request));
                } finally { name.release(); }
                long rejected = requests.stream().filter(Future::failed).count();
                assertTrue(rejected > 0 && rejected < requests.size());
            } finally { release.countDown(); }
            assertEquals(placement, completed(result).result());
            requests.forEach(request -> assertTrue(completed(request).failed()));
        }
    }

    static <T> Future<T> completed(Future<T> future) {
        CountDownLatch done = new CountDownLatch(1);
        future.onComplete(ignored -> done.countDown());
        try { assertTrue(done.await(10, TimeUnit.SECONDS), "Placement operation timed out"); }
        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new AssertionError(error); }
        return future;
    }

    @Test void closeReturnsTheContextLoopWhileWorkDrainsAndKeepsTheDirectoryOwned() throws Exception {
        try (var fixture = new ReplicationFixture("primary", 64, directory)) {
            var options = config(fixture);
            var strategyStarted = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var calls = new java.util.concurrent.atomic.AtomicInteger();
            var strategy = new PartitionKeyStrategy() {
                @Override public String id() {
                    if (calls.incrementAndGet() == 2) {
                        strategyStarted.countDown();
                        try {
                            if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Test timed out");
                        } catch (InterruptedException error) { throw new IllegalStateException(error); }
                    }
                    return BUILT_IN_ID;
                }
                @Override public byte[] encode(Object key) { return PartitionKeyStrategy.builtIn().encode(key); }
            };
            var active = fixture.caching.publishPartitionPlacement(options, strategy);
            try {
                assertTrue(strategyStarted.await(5, TimeUnit.SECONDS));
                var queued = fixture.caching.resolvePartitionPlacement(options);
                var eventLoop = fixture.context.getContextEventLoopGroup().next();
                var closeReturned = eventLoop.submit(fixture.caching::closeReplication);
                var marker = eventLoop.submit(() -> true);
                assertTrue(marker.get(2, TimeUnit.SECONDS));
                closeReturned.get(2, TimeUnit.SECONDS);
                assertTrue(active.failed());
                assertTrue(queued.failed());
                assertFalse(fixture.caching.closeReplicationAsync().isComplated());
                assertThrows(IllegalStateException.class, () -> new CachePersistence(fixture.context));
            } finally { release.countDown(); }
            assertTrue(completed(fixture.caching.closeReplicationAsync()).succeeded());
            assertTrue(active.failed());
            try (var restarted = new ReplicationFixture("primary", 64, directory)) {
                assertNotNull(restarted.cache("inventory"));
            }
        }
    }

    @Test void aDefinitelyOversizeFirstPlacementDoesNotReserveItsName() throws Exception {
        try (var fixture = new ReplicationFixture("primary", 64, directory)) {
            fixture.context.getAppRookConfig().setCacheJournalMaxBytes(4096);
            for (String name : java.util.List.of("too-large", "after-restart")) {
                var opts = config(fixture);
                opts.setName(name);
                opts.getPartitioning().setPartitionCount(250);
                var rejected = completed(fixture.caching.publishPartitionPlacement(opts));
                assertTrue(rejected.failed());
                assertTrue(rejected.cause().getMessage().contains("disk capacity"));
            }
            assertNotNull(fixture.cache("too-large"));
            try (var files = Files.walk(directory)) {
                assertFalse(files.anyMatch(path -> path.toString().endsWith(".placement.wal")));
            }
        }
        try (var next = new ReplicationFixture("primary", 64, directory)) {
            assertNotNull(next.cache("after-restart"));
        }
    }
}
