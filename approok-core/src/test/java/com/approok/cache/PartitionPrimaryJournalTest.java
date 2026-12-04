package com.approok.cache;

import com.approok.core.type.CacheMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static java.nio.file.StandardOpenOption.WRITE;
import static org.junit.jupiter.api.Assertions.*;

class PartitionPrimaryJournalTest {
    private static final String OLD = "store-a";
    private static final String NEW = "store-b";
    private static final String THIRD = "store-c";
    private static final PartitionPlacement PLACEMENT = new PartitionPlacement("inventory", "authority", 1, "builtin-v1",
            List.of(List.of(OLD, NEW, THIRD), List.of(OLD, NEW, THIRD)));

    @TempDir Path directory;

    @Test void verifiedHandoffFencesTheOldWriterAcrossRestartAndRequiresReplicaReplay() {
        var first = put("first");
        try (var source = open(OLD, 0); var target = open(NEW, 0)) {
            assertThrows(IllegalStateException.class, () -> target.commitPrimary(1, first, deliveries(OLD, THIRD)));
            assertEquals(1L, source.commitPrimary(1, first, deliveries(NEW, THIRD)));
            assertThrows(IllegalStateException.class, () -> target.applyReplica(OLD, 1, 2, first));
            assertThrows(IllegalStateException.class, () -> source.freeze(1, NEW));
            assertThrows(IllegalStateException.class, () -> source.commitPrimary(1, put("late"), deliveries(NEW, THIRD)));
            assertEquals("first", source.get("k"));
            assertThrows(IllegalStateException.class, () -> target.commitPrimary(2, first, deliveries(OLD, THIRD)));
        }

        try (var source = open(OLD, 0); var target = open(NEW, 0); var third = open(THIRD, 0)) {
            assertThrows(IllegalStateException.class, () -> source.freeze(1, THIRD));
            assertThrows(IllegalStateException.class, () -> source.freeze(1, NEW));
            target.applyReplica(OLD, 1, 1, first);
            source.acknowledge(source.pendingDeliveries().getFirst().index);
            assertThrows(IllegalStateException.class, () -> source.freeze(1, NEW));
            third.applyReplica(OLD, 1, 1, first);
            source.acknowledge(source.pendingDeliveries().getFirst().index);
            var fence = source.freeze(1, NEW);
            assertEquals(1L, fence.sequence());

            try (var otherPartition = open(NEW, 1)) {
                assertThrows(IllegalStateException.class, () -> otherPartition.activate(fence));
            }
            target.activate(fence);
            third.activate(fence);
            assertThrows(IllegalStateException.class, () -> source.commitPrimary(1, put("stale"), deliveries(NEW, THIRD)));
            assertThrows(IllegalStateException.class, () -> source.commitPrimary(2, put("forged"), deliveries(NEW, THIRD)));
            assertThrows(IllegalStateException.class, () -> third.commitPrimary(2, put("wrong"), deliveries(OLD, NEW)));
            assertThrows(IllegalStateException.class, () -> target.applyReplica(OLD, 1, 2, put("stale")));
            assertEquals(2L, target.commitPrimary(2, put("current"), deliveries(OLD, THIRD)));
            target.activate(fence); // lost activation reply after another write
            source.activate(fence);
            source.applyReplica(NEW, 2, 2, put("current"));
            assertEquals("current", source.get("k"));
        }

        try (var source = open(OLD, 0); var target = open(NEW, 0)) {
            assertThrows(IllegalStateException.class, () -> source.commitPrimary(1, first, deliveries(NEW, THIRD)));
            assertThrows(IllegalStateException.class, () -> source.commitPrimary(2, first, deliveries(NEW, THIRD)));
            assertThrows(IllegalStateException.class, () -> target.commitPrimary(1, first, deliveries(OLD, THIRD)));
            assertEquals(3L, target.commitPrimary(2, put("after-restart"), deliveries(OLD, THIRD)));
        }
    }

    @Test void aReplicaMustHaveTheExactFencedSequenceEvenIfTheSourceOutboxWasCleared() {
        try (var source = open(OLD, 0); var target = open(NEW, 0)) {
            assertEquals(1L, source.commitPrimary(1, put("one"), deliveries(NEW, THIRD)));
            for (var delivery : source.pendingDeliveries()) source.acknowledge(delivery.index);
            var fence = source.freeze(1, NEW);
            assertThrows(IllegalStateException.class, () -> target.activate(fence));
            assertThrows(IllegalStateException.class, () -> target.applyReplica(THIRD, 1, 1, put("wrong-source")));
            target.applyReplica(OLD, 1, 1, put("one"));
            target.applyReplica(OLD, 1, 1, put("duplicate"));
            target.activate(fence);
            assertEquals("one", target.get("k"));
        }
    }

    @Test void tornWalFrameDropsTheMutationOutboxAndSequenceTogether() throws Exception {
        try (var source = open(OLD, 0)) {
            assertThrows(IllegalArgumentException.class, () -> source.commitPrimary(1, put("incomplete"), deliveries(NEW)));
            assertNull(source.get("k"));
            assertEquals(1L, source.commitPrimary(1, put("committed"), deliveries(NEW, THIRD)));
            for (var delivery : source.pendingDeliveries()) source.acknowledge(delivery.index);
        }
        Path wal = wal(OLD, 0);
        long before = Files.size(wal);
        try (var source = open(OLD, 0)) {
            assertEquals(2L, source.commitPrimary(1, put("torn"), deliveries(NEW, THIRD)));
            assertEquals(2, source.pendingDeliveries().size());
        }
        try (var file = FileChannel.open(wal, WRITE)) {
            file.truncate(Files.size(wal) - 1);
            file.force(true);
        }
        try (var source = open(OLD, 0)) {
            assertEquals(before, Files.size(wal));
            assertEquals("committed", source.get("k"));
            assertTrue(source.pendingDeliveries().isEmpty());
            assertEquals(2L, source.commitPrimary(1, put("retried"), deliveries(NEW, THIRD)));
            for (var delivery : source.pendingDeliveries()) {
                assertEquals(2L, delivery.sequence);
                assertEquals(1L, delivery.operationTerm);
            }
        }
    }

    @Test void cachingOpensOneLocalJournalFromThePublishedPlacement() {
        try (var fixture = new ReplicationFixture("primary", 64, directory)) {
            fixture.deterministicWorkers = true;
            String local = fixture.context.getCacheReplicationIdentity();
            fixture.node("replica", false).setCacheReplicationIdentity(NEW);
            var config = new CacheConfig<String>("inventory").setCacheMode(CacheMode.PARTITIONED)
                    .setPartitioning(new PartitioningConfig().setEnabled(true).setPartitionCount(16).setMinStoreNodes(2)
                            .setLayoutAuthorityIdentity(local));
            var published = fixture.caching.publishPartitionPlacement(config);
            PartitionPlacementTest.completed(published);
            assertTrue(published.succeeded(), () -> String.valueOf(published.cause()));
            var first = fixture.caching.openPartition(config, 0);
            var second = fixture.caching.openPartition(config, 0);
            PartitionPlacementTest.completed(first);
            PartitionPlacementTest.completed(second);
            assertNotNull(first.result(), () -> String.valueOf(first.cause()));
            assertSame(first.result(), second.result());
            assertTrue(published.result().partitions().getFirst().contains(local));
            assertNull(fixture.caching.getCache("inventory"));
        }
    }

    private PartitionPrimaryJournal open(String store, int partition) {
        return new PartitionPrimaryJournal(new CacheDurableStore(wal(store, partition), 64 * 1024), store, PLACEMENT, partition);
    }

    private Path wal(String store, int partition) {
        return directory.resolve(store + "-" + partition + ".wal");
    }

    private static CacheDurableStore.Mutation put(String value) {
        return new CacheDurableStore.Mutation("k", value, null, false, null, null);
    }

    private static List<CacheRemoteQueueEntry> deliveries(String... stores) {
        return java.util.Arrays.stream(stores).map(store -> {
            var entry = new CacheRemoteQueueEntry(store, new CacheMessage<>());
            entry.targetIdentity = store;
            return entry;
        }).toList();
    }
}
