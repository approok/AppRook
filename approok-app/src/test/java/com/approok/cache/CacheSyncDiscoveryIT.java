package com.approok.cache;

import com.approok.core.socket.SocketAddress;
import com.approok.core.type.CacheMode;
import com.approok.testkit.WilabsClusterTestLauncher;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

class CacheSyncDiscoveryIT {
    @Test
    void nonStoreNodeReadsPartitionedCacheThroughTheClusterWithoutCopyingItLocally() throws Exception {
        String clusterName = "app-cache-test-" + UUID.randomUUID();
        String storeName = "cache-store";
        String cacheName = "partitioned-test";
        var addresses = loopbackAddresses();
        try (var discovery = WilabsClusterTestLauncher.startDiscoveryServer(clusterName, addresses.get(0), addresses.get(1));
                var store = WilabsClusterTestLauncher.startClusterNode(clusterName, storeName, addresses.get(0), addresses.get(2))) {
            var created = new CompletableFuture<Cache<String>>();
            store.app().caching().createOrGetCache(new CacheConfig<String>(cacheName).setCacheMode(CacheMode.PARTITIONED)
                    .setStoreGroup(CacheGroup.nodeName(storeName)), created::complete);
            Cache<String> storeCache = created.get(10, SECONDS);
            assertNotNull(storeCache);
            assertEquals("value", WilabsClusterTestLauncher.<String>await(callback -> storeCache.put("entry", "value").onComplete(callback)));

            try (var client = WilabsClusterTestLauncher.startClusterNode(clusterName, "cache-client", addresses.get(0), addresses.get(3))) {
                AppRookCache<String> clientCache = client.app().caching().cache(cacheName);
                assertNotNull(clientCache, "The non-store node must receive the descriptor at startup");
                assertSame(clientCache, client.app().caching().getCache(cacheName));
                var rows = WilabsClusterTestLauncher.<List<Map.Entry<Object, String>>>await(clientCache::getAll);
                assertEquals(List.of(Map.entry("entry", "value")), rows);
                assertTrue(clientCache.store().isEmpty());
                assertEquals("value", storeCache.get("entry"));
            }
        }
    }

    private static List<SocketAddress> loopbackAddresses() throws Exception {
        var local = InetAddress.getByName("127.0.0.1");
        try (var discovery = new ServerSocket(0, 1, local);
                var discoveryCommunication = new ServerSocket(0, 1, local);
                var store = new ServerSocket(0, 1, local);
                var client = new ServerSocket(0, 1, local)) {
            return List.of(address(discovery), address(discoveryCommunication), address(store), address(client));
        }
    }

    private static SocketAddress address(ServerSocket socket) {
        return SocketAddress.inetSocketAddress(socket.getLocalPort(), "127.0.0.1");
    }
}
