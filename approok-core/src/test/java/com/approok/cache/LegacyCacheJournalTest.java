package com.approok.cache;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.approok.core.doc.CompactDocument;
import com.approok.core.type.CacheMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LegacyCacheJournalTest {
    private static final long CAPACITY = 1_000_000;

    @TempDir
    Path directory;

    @Test
    void recoversWiLabsValuesAndQueuedMessagesAndKeepsNewWrites() throws Exception {
        Path journal = directory.resolve("cache.wal");
        // Recorded with the WiLabs packages in the 9.3.24 core artifact.
        try (var fixture = Objects.requireNonNull(getClass().getResourceAsStream("wilabs-namespace-cache.wal"))) {
            Files.copy(fixture, journal);
        }

        try (var store = new CacheDurableStore(journal, CAPACITY)) {
            var entry = assertInstanceOf(CacheEntryImpl.class, store.state().data.get("saved"));
            assertEquals("entry-key", entry.getKey());
            var value = assertInstanceOf(CompactDocument.class, entry.getValue());
            assertArrayEquals(CacheMode.values(), assertInstanceOf(CacheMode[].class, value.get("modes")));

            var queued = new CacheRemoteQueueEntry(store.state().pending.get(7L), store.state().stream);
            assertEquals("offline-node", queued.getTargetNodeId());
            assertEquals("fixture", queued.getMessage().getCacheName());
            assertInstanceOf(CompactDocument.class, queued.getMessage().getValue());

            store.mutate(new CacheDurableStore.Mutation("new", "appended", null, false, null, null));
        }

        try (var store = new CacheDurableStore(journal, CAPACITY)) {
            assertEquals("appended", store.state().data.get("new"));
            assertInstanceOf(CacheEntryImpl.class, store.state().data.get("saved"));
        }
    }
}
