package com.approok.cache;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import static java.nio.file.StandardOpenOption.*;
import static org.junit.jupiter.api.Assertions.*;

class CacheJournalTest {
    @TempDir Path directory;
    private Path journal() { return directory.resolve("cache.wal"); }
    private CacheDurableStore open() { return new CacheDurableStore(journal(), 64 * 1024); }
    private CacheDurableStore.Mutation put(String value) {
        return new CacheDurableStore.Mutation("k", value, null, false, "stream", new CacheDurableStore.Receipt(1, 100, null));
    }
    private List<CacheRemoteQueueEntry> entries() {
        List<CacheRemoteQueueEntry> batch = new ArrayList<>();
        for (int i = 1; i <= 3; i++) {
            CacheMessage<Object> message = new CacheMessage<>(); message.setKey("k" + i); message.setValue("v");
            CacheRemoteQueueEntry entry = new CacheRemoteQueueEntry("replica", message);
            entry.sequence = i; entry.targetIdentity = "replica-identity"; batch.add(entry);
        }
        return batch;
    }

    @Test void incompleteFinalBatchIsDiscardedAtomicallyAndNextAppendRecovers() throws Exception {
        long committed;
        try (var store = open()) { store.mutate(put("committed")); committed = Files.size(journal()); store.enqueue(entries()); }
        try (FileChannel file = FileChannel.open(journal(), WRITE)) { file.truncate(Files.size(journal()) - 7); file.force(true); }
        try (var store = open()) {
            assertEquals(committed, Files.size(journal()));
            assertTrue(store.state().pending.isEmpty()); assertEquals("committed", store.state().data.get("k"));
            store.enqueue(entries());
        }
        try (var store = open()) { assertEquals(Set.of(1L, 2L, 3L), store.state().pending.keySet()); }
    }

    @Test void incompleteHeaderTailIsDiscardedButValidRecordsRemain() throws Exception {
        long committed;
        try (var store = open()) { store.mutate(put("v")); committed = Files.size(journal()); }
        Files.write(journal(), new byte[]{1, 2, 3, 4, 5}, APPEND);
        try (var store = open()) { assertEquals(committed, Files.size(journal())); assertEquals("v", store.state().data.get("k")); }
    }

    @Test void completeCorruptionFailsClosedInsteadOfDroppingAcceptedData() throws Exception {
        try (var store = open()) { store.mutate(put("v")); }
        byte[] bytes = Files.readAllBytes(journal()); bytes[bytes.length - 8] ^= 0x4;
        Files.write(journal(), bytes);
        assertThrows(IllegalStateException.class, this::open);
        assertArrayEquals(bytes, Files.readAllBytes(journal()));
    }

    @Test void corruptLengthCannotMasqueradeAsAnIncompleteFrame() throws Exception {
        try (var store = open()) { store.mutate(put("v")); }
        byte[] bytes = Files.readAllBytes(journal()); ByteBuffer.wrap(bytes).putInt(4, 60_000);
        Files.write(journal(), bytes);
        assertThrows(IllegalStateException.class, this::open);
    }

    @Test void checkpointsBoundDiskAndPreserveReceiptsDataPendingAndSequence() throws Exception {
        String stream;
        try (var store = new CacheDurableStore(journal(), 16 * 1024)) {
            stream = store.state().stream; store.enqueue(entries()); store.acknowledge(1);
            for (int i = 0; i < 100; i++) store.mutate(put("value-" + i));
            assertTrue(Files.size(journal()) <= 16 * 1024);
        }
        try (var store = new CacheDurableStore(journal(), 16 * 1024)) {
            assertEquals(stream, store.state().stream); assertEquals(3, store.state().sequence);
            assertEquals(Set.of(2L, 3L), store.state().pending.keySet());
            assertEquals("value-99", store.state().data.get("k")); assertEquals(1, store.state().receipts.get("stream").sequence());
        }
    }

    @Test void oversizedTransactionRejectsBeforeMutatingJournalOrData() throws Exception {
        try (var store = open()) {
            store.mutate(put("kept")); long size = Files.size(journal());
            assertThrows(IllegalStateException.class, () -> store.mutate(put("x".repeat(70_000))));
            assertEquals(size, Files.size(journal())); assertEquals("kept", store.state().data.get("k"));
        }
        try (var store = open()) { assertEquals("kept", store.state().data.get("k")); }
    }

    @Test void diskWriteFailurePoisonsJournalAndKeepsAcceptedOperations() throws Exception {
        try (var store = open()) {
            store.enqueue(entries());
            var field = CacheDurableStore.class.getDeclaredField("channel"); field.setAccessible(true);
            ((FileChannel) field.get(store)).close();
            assertThrows(IllegalStateException.class, () -> store.acknowledge(1));
            assertThrows(IllegalStateException.class, () -> store.mutate(put("lost")));
            assertEquals(3, store.state().pending.size()); assertTrue(store.state().data.isEmpty());
        }
        try (var store = open()) { assertEquals(3, store.state().pending.size()); assertTrue(store.state().data.isEmpty()); }
    }

    @Test void abandonedCheckpointNeverOverridesTheCommittedWal() throws Exception {
        try (var store = open()) { store.mutate(put("v")); }
        Files.write(directory.resolve("cache.wal.next"), new byte[]{1, 2, 3});
        try (var store = open()) { assertEquals("v", store.state().data.get("k")); }
    }

    @Test void tornHandoffImportCannotCommitOwnershipWithoutItsPendingEntries() throws Exception {
        long committed;
        try (var store = open()) {
            var original = new CachePrimaryHandoff.State(); store.leadership(original); committed = Files.size(journal());
            var imported = new CachePrimaryHandoff.State(original); imported.term = 1; store.importHandoff(entries(), imported);
        }
        try (FileChannel file = FileChannel.open(journal(), WRITE)) { file.truncate(Files.size(journal()) - 5); file.force(true); }
        try (var store = open()) {
            assertEquals(committed, Files.size(journal())); assertTrue(store.state().pending.isEmpty()); assertEquals(0, store.state().leadership.term);
            var imported = new CachePrimaryHandoff.State(store.state().leadership); imported.term = 1; store.importHandoff(entries(), imported);
        }
        try (var store = open()) { assertEquals(3, store.state().pending.size()); assertEquals(1, store.state().leadership.term); }
    }

    @Test void tornRetirementCannotDropEntriesOrLoseItsCommitReceipt() throws Exception {
        try (var store = open()) {
            store.enqueue(entries()); store.leadership(new CachePrimaryHandoff.State());
            var retired = new CachePrimaryHandoff.State(store.state().leadership); retired.exportRetired = true;
            store.retireHandoff(List.of(1L, 2L, 3L), retired);
        }
        try (FileChannel file = FileChannel.open(journal(), WRITE)) { file.truncate(Files.size(journal()) - 5); file.force(true); }
        try (var store = open()) {
            assertEquals(3, store.state().pending.size()); assertFalse(store.state().leadership.exportRetired);
            var retired = new CachePrimaryHandoff.State(store.state().leadership); retired.exportRetired = true;
            store.retireHandoff(List.of(1L, 2L, 3L), retired);
        }
        try (var store = open()) { assertTrue(store.state().pending.isEmpty()); assertTrue(store.state().leadership.exportRetired); }
    }
}
