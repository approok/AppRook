package com.approok.cache;

import com.approok.core.async.AsyncResult;
import com.approok.core.buffer.Buffer;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.message.TCPMessage;
import com.approok.core.type.CacheMode;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;

class PartitionLayoutTest {
    private static final List<PartitionLayout.Store> STORES = List.of(
            new PartitionLayout.Store("store-a", "host-1"),
            new PartitionLayout.Store("store-b", "host-1"),
            new PartitionLayout.Store("store-c", "host-2"));

    @Test void stableIdentitiesProduceTheSamePrimaryAndReplicaDespiteMemberOrder() {
        var config = new PartitioningConfig().setEnabled(true);
        var first = PartitionLayout.plan(config, STORES, PartitionKeyStrategy.builtIn());
        var reordered = PartitionLayout.plan(config, STORES.reversed(), PartitionKeyStrategy.builtIn());
        config.setPartitionCount(16).setCopiesPerPartition(1);

        var primaryStores = new HashSet<String>();
        assertEquals(256, first.partitionCount());
        for (int partition = 0; partition < first.partitionCount(); partition++) {
            var owners = first.owners(partition);
            assertEquals(owners, reordered.owners(partition));
            assertEquals(2, Set.copyOf(owners).size());
            primaryStores.add(owners.getFirst());
        }
        assertEquals(Set.of("store-a", "store-b", "store-c"), primaryStores);
        assertThrows(IndexOutOfBoundsException.class, () -> first.owners(256));
    }

    @Test void storeMinimumCanBeChangedAndRequiredFailureDomainsRemainDistinct() {
        var config = new PartitioningConfig().setEnabled(true);
        assertThrows(IllegalStateException.class, () -> PartitionLayout.plan(config, STORES.subList(0, 2),
                PartitionKeyStrategy.builtIn()));
        config.setMinStoreNodes(2);
        var twoStores = PartitionLayout.plan(config, STORES.subList(0, 2), PartitionKeyStrategy.builtIn());
        assertEquals(Set.of("store-a", "store-b"), Set.copyOf(twoStores.owners(0)));
        config.setMinStoreNodes(1);
        assertThrows(IllegalArgumentException.class, () -> PartitionLayout.plan(config, STORES,
                PartitionKeyStrategy.builtIn()));
        config.setMinStoreNodes(3).setFailureDomainAttribute("host");
        var required = PartitionLayout.plan(config, STORES, PartitionKeyStrategy.builtIn());
        for (int partition = 0; partition < required.partitionCount(); partition++) {
            assertTrue(required.owners(partition).contains("store-c"));
        }
        var oneDomain = List.of(STORES.get(0), STORES.get(1), new PartitionLayout.Store("store-c", "host-1"));
        assertThrows(IllegalStateException.class, () -> PartitionLayout.plan(config, oneDomain,
                PartitionKeyStrategy.builtIn()));
        config.setFailureDomainPolicy(PartitioningConfig.FailureDomainPolicy.PREFER_DISTINCT);
        assertEquals(2, PartitionLayout.plan(config, oneDomain, PartitionKeyStrategy.builtIn()).owners(0).size());
    }

    @Test void equalMapKeysCanUseAnExplicitVersionedCanonicalEncoding() {
        var first = new LinkedHashMap<String, Integer>();
        first.put("Aa", 1);
        first.put("BB", 2);
        var second = new LinkedHashMap<String, Integer>();
        second.put("BB", 2);
        second.put("Aa", 1);
        assertEquals(first, second);

        var defaultLayout = PartitionLayout.plan(new PartitioningConfig().setEnabled(true), STORES,
                PartitionKeyStrategy.builtIn());
        assertThrows(IllegalArgumentException.class, () -> defaultLayout.partitionOf(first));
        assertEquals(defaultLayout.partitionOf(new String(new char[]{'k'})), defaultLayout.partitionOf("k"));
        PartitionKeyStrategy strategy = new PartitionKeyStrategy() {
            @Override public String id() { return "sorted-map-v1"; }
            @Override public byte[] encode(Object key) {
                return new TreeMap<>((Map<?, ?>) key).toString().getBytes(StandardCharsets.UTF_8);
            }
        };
        var config = new PartitioningConfig().setEnabled(true).setKeyStrategy(strategy.id());
        var layout = PartitionLayout.plan(config, STORES, strategy);
        assertEquals(layout.partitionOf(first), layout.partitionOf(second));
        assertThrows(IllegalArgumentException.class, () -> PartitionLayout.plan(config, STORES,
                PartitionKeyStrategy.builtIn()));
    }

    @Test void planningUsesTheStoreGroupAndPersistentIdentitiesWithoutRegisteringCaches() {
        try (var fixture = new ReplicationFixture()) {
            fixture.context.setAttributes(Map.of("role", "router"));
            for (var store : STORES) {
                var node = fixture.node("discovery-" + store.identity(), false);
                node.setCacheReplicationIdentity(store.identity());
                node.setAttributes(Map.of("role", "store", "host", store.failureDomain()));
            }
            var ephemeral = fixture.node("ephemeral", false);
            ephemeral.setAttributes(Map.of("role", "store"));
            var nonStore = fixture.node("client", false);
            nonStore.setCacheReplicationIdentity("client-persistent");

            var options = new CacheConfig<String>("inventory").setCacheMode(CacheMode.PARTITIONED)
                    .setStoreGroup(CacheGroup.attribute("role", "store"))
                    .setPartitioning(new PartitioningConfig().setEnabled(true).setFailureDomainAttribute("host"));
            var layout = fixture.caching.planPartitions(options);
            for (int partition = 0; partition < layout.partitionCount(); partition++) {
                assertTrue(layout.owners(partition).contains("store-c"));
                assertTrue(layout.owners(partition).stream().allMatch(identity -> identity.startsWith("store-")));
            }
            assertThrows(UnsupportedOperationException.class,
                    () -> fixture.caching.createOrGetCache(options, result -> fail("Unexpected registration")));
            assertNull(fixture.caching.getCache("inventory"));
            assertTrue(fixture.sent.isEmpty());
        }
    }

    @Test void legacyJsonAndExistingCacheCannotSilentlyActivatePartitioning() {
        var legacy = Json.decodeValue("{\"name\":\"data\",\"cacheMode\":\"PARTITIONED\"}", CacheConfig.class);
        assertNull(legacy.getPartitioning());
        assertFalse(new JsonObject(Json.encode(legacy)).containsKey("partitioning"));
        var explicit = Json.decodeValue("""
                {"name":"data","cacheMode":"PARTITIONED","partitioning":{"enabled":true,"partitionCount":64}}
                """, CacheConfig.class);
        assertTrue(explicit.getPartitioning().isEnabled());
        assertEquals(64, explicit.getPartitioning().getPartitionCount());
        try (var fixture = new ReplicationFixture()) {
            fixture.cache.putLocal("existing", "value");
            assertThrows(UnsupportedOperationException.class,
                    () -> fixture.caching.createOrGetCache(explicit, result -> fail("Unexpected registration")));
            var descriptor = fixture.cache.toJsonObject().put("primaryNodeId", "other-primary")
                    .put("config", new JsonObject(Json.encode(explicit)));
            List<AsyncResult<Void>> replies = new ArrayList<>();
            Buffer payload = descriptor.toBuffer();
            try {
                fixture.caching.getCacheMessageHandler().create(new TCPMessage(payload), replies::add);
            } finally {
                payload.release();
            }
            assertEquals(1, replies.size());
            assertInstanceOf(UnsupportedOperationException.class, replies.getFirst().cause());

            var sync = new CacheSyncHolder();
            sync.getCacheInfo().add(descriptor.encode());
            replies.clear();
            fixture.caching.getCacheMessageHandler().syncResponse(sync, replies::add);
            assertEquals(1, replies.size());
            assertInstanceOf(UnsupportedOperationException.class, replies.getFirst().cause());
            assertEquals("primary", fixture.cache.getPrimaryNodeId());
            assertEquals("value", fixture.cache.get("existing"));
        }
    }
}
