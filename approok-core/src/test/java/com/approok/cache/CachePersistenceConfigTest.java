package com.approok.cache;

import com.approok.core.app.AppRookConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.json.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class CachePersistenceConfigTest {
    @TempDir Path root;

    @Test void constructorsAndOmittedJsonPropertyDisablePersistenceWhileAnExplicitPathEnablesIt() {
        assertNull(new AppRookConfig().getCachePersistenceDirectory());
        assertNull(AppRookConfig.defaultConfig().getCachePersistenceDirectory());
        assertNull(AppRookConfig.of(new JsonObject()).getCachePersistenceDirectory());
        assertNull(AppRookConfig.of(new JsonObject().put("cachePersistenceDirectory", null)).getCachePersistenceDirectory());
        var configured = AppRookConfig.of(new JsonObject().put("cachePersistenceDirectory", root.toString()));
        assertEquals(root.toString(), configured.getCachePersistenceDirectory());
        configured.setCachePersistenceDirectory(null);
        assertNull(configured.getCachePersistenceDirectory());
        assertThrows(IllegalArgumentException.class, () -> configured.setCachePersistenceDirectory(" "));
    }

    private ReplicationFixture defaultNode(String id) {
        // Match the old persistent node's logical name, without specifying or disabling a directory.
        return new ReplicationFixture(id, 64, null, context -> context.setName("durable-node"));
    }

    @Test void defaultsIgnoreLockedOldDataAndOutboxWithoutChangingTheFiles() throws Exception {
        Map<Path, byte[]> before = new HashMap<>();
        try (var old = new ReplicationFixture("primary", 64, root)) {
            old.node("offline", false).setCacheReplicationIdentity("offline-identity");
            assertTrue(old.cache.put("key", "old-disk-value").succeeded());
            assertEquals(1, old.cache.getRemoteQueue().size());
            try (var files = Files.walk(root)) {
                // Windows prevents reads of the exclusively locked owner.lock itself.
                for (Path file : files.filter(Files::isRegularFile)
                        .filter(path -> !path.getFileName().toString().equals("owner.lock")).toList())
                    before.put(file, Files.readAllBytes(file));
            }
            try (var one = defaultNode("primary"); var two = defaultNode("replica")) {
                assertEquals(one.context.getName(), two.context.getName());
                assertNull(one.context.getCacheReplicationIdentity()); assertNull(two.context.getCacheReplicationIdentity());
                assertNull(one.cache.durableStore); assertNull(two.cache.durableStore);
                assertTrue(one.cache.store().isEmpty()); assertTrue(two.cache.store().isEmpty());
                assertTrue(one.cache.getRemoteQueue().isEmpty()); assertTrue(two.cache.getRemoteQueue().isEmpty());
                one.cache.putLocal("key", "memory-only");
                assertEquals("old-disk-value", old.cache.store().get("key"));
            }
            for (var entry : before.entrySet()) assertArrayEquals(entry.getValue(), Files.readAllBytes(entry.getKey()));
            try (var files = Files.walk(root)) { assertEquals(before.size() + 1L, files.filter(Files::isRegularFile).count()); }
        }
        try (var restarted = defaultNode("primary-v2")) {
            assertTrue(restarted.cache.store().isEmpty()); assertTrue(restarted.cache.getRemoteQueue().isEmpty());
        }
    }

    @Test void optingBackIntoTheSameDirectoryRestoresItsDataIdentityAndPendingQueue() {
        String identity;
        try (var durable = new ReplicationFixture("primary", 64, root)) {
            identity = durable.context.getCacheReplicationIdentity();
            durable.node("offline", false).setCacheReplicationIdentity("offline-identity");
            assertTrue(durable.cache.put("key", "durable-value").succeeded());
        }
        try (var memory = defaultNode("primary")) {
            memory.cache.putLocal("key", "temporary-value");
            assertNull(memory.cache.durableStore);
        }
        try (var recovered = new ReplicationFixture("primary-v2", 64, root)) {
            assertEquals(identity, recovered.context.getCacheReplicationIdentity());
            assertEquals("durable-value", recovered.cache.store().get("key"));
            assertEquals(Set.of(1L), recovered.cache.getRemoteQueue().keySet());
        }
    }

    @Test void createOrGetReusesClusterSynchronizedCacheAndCreatesOnlyMissingNamesInDefaultMode() {
        try (var primary = defaultNode("primary"); var replica = defaultNode("replica")) {
            var source = primary.cache("shared");
            source.putLocal("key", "cluster-value");
            CacheSyncHolder synchronizedState = new CacheSyncHolder();
            synchronizedState.getCacheInfo().add(source.toJsonObject().put("type", Cache.class.getName()).encode());
            synchronizedState.getEntries().add(CacheMessage.from(source, "key", "cluster-value"));
            List<AsyncResult<Void>> syncResults = new ArrayList<>();
            replica.caching.getCacheMessageHandler().syncResponse(synchronizedState, syncResults::add);
            assertEquals(1, syncResults.size()); assertTrue(syncResults.getFirst().succeeded());
            Cache<Object> existing = replica.caching.cache("shared");
            List<Cache<Object>> found = new ArrayList<>();
            replica.caching.createOrGetCache(new CacheConfig<Object>("shared"), found::add);
            replica.caching.<Object>createOrGetCache("shared", found::add);
            assertEquals(2, found.size()); assertSame(existing, found.get(0)); assertSame(existing, found.get(1));
            assertEquals("primary", existing.getPrimaryNodeId());
            assertEquals("cluster-value", existing.store().get("key"));
            assertNull(existing.durableStore); assertTrue(replica.sent.isEmpty());

            List<Cache<Object>> created = new ArrayList<>();
            replica.caching.<Object>createOrGetCache("absent", created::add);
            assertEquals(1, created.size()); assertSame(created.getFirst(), replica.caching.getCache("absent"));
            assertEquals("replica", created.getFirst().getPrimaryNodeId()); assertTrue(created.getFirst().store().isEmpty());
            replica.caching.<Object>createOrGetCache("absent", created::add);
            assertSame(created.get(0), created.get(1)); assertNull(created.getFirst().durableStore);
        }
    }
}
