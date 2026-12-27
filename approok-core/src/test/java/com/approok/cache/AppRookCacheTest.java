package com.approok.cache;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.approok.core.Context;
import com.approok.core.app.AppRookConfig;
import com.approok.core.type.CacheMode;
import com.approok.core.type.QueueCapacityMode;

class AppRookCacheTest {
    private Context context;
    private Caching registry;

    @BeforeEach
    void openLocalRegistry() {
        var settings = new AppRookConfig();
        settings.setContextThreadCount(1);
        settings.setWorkerThreadCount(1);
        context = new Context(settings) {
            @Override public Caching caching() { return registry; }
        };
        context.setId("local");
        registry = new Caching(context);
    }

    @AfterEach
    void closeLocalRegistry() throws Exception {
        try {
            registry.closeReplication();
        } finally {
            var workers = context.getWorkerEventLoopGroup().shutdownGracefully(0, 1, SECONDS);
            var loops = context.getContextEventLoopGroup().shutdownGracefully(0, 1, SECONDS);
            workers.get(5, SECONDS);
            loops.get(5, SECONDS);
        }
    }

    @Test
    void newAndLegacyLookupsShareTheRegisteredCacheAndSettings() {
        assertTrue(Arrays.asList(CacheWrapper.class.getInterfaces()).contains(WiCache.class));
        var config = new CacheConfig<String>("catalog").setCacheMode(CacheMode.LOCAL);
        var created = new AtomicReference<AppRookCache<String>>();
        registry.createOrGetCache(config, created::set);

        AppRookCache<String> cache = registry.cache("catalog");
        WiCache<String> legacy = registry.getCache("catalog");
        AppRookCacheConfig<String> settings = cache.getConfig();
        assertSame(created.get(), cache);
        assertSame(cache, legacy);
        assertSame(config, settings);
        assertTrue(cache.put("item", "first").succeeded());
        assertEquals("first", legacy.get("item"));
        assertEquals("first", legacy.put("item", "second").result());
        assertEquals("second", cache.get("item"));
    }

    @Test
    void aLegacyOnlyCacheKeepsItsIdentityThroughEveryRegistryLookup() {
        var config = new CacheConfig<String>("legacy").setCacheMode(CacheMode.LOCAL);
        var legacy = (WiCache<?>) Proxy.newProxyInstance(WiCache.class.getClassLoader(),
                new Class<?>[] { WiCache.class }, (proxy, method, args) -> switch (method.getName()) {
                    case "getConfig" -> config;
                    case "getName" -> config.getName();
                    default -> throw new AssertionError(method);
                });
        assertFalse(legacy instanceof AppRookCache<?>);
        registry.addCache(legacy);
        assertSame(legacy, registry.getCache("legacy"));
        assertSame(legacy, registry.getWiCache("legacy"));
        assertSame(legacy, registry.getCache(config));
        assertTrue(registry.isStoreNode(legacy, context));
    }

    @Test
    void queueLookupsPreserveEntryTypesAndLegacyRegistration() {
        var config = new QueueCacheConfig<String>("jobs", QueueCapacityMode.HOLD_EXISTING, 2)
                .setCacheMode(CacheMode.LOCAL);
        var created = new AtomicReference<QueueCache<String>>();
        registry.createOrGetQueueCache(config, created::set);

        AppRookCache<QueueEntry<String>> cache = registry.queueCache("jobs");
        assertSame(created.get(), cache);
        assertSame(config, cache.getConfig());
        assertTrue(created.get().putVal("first", "payload").succeeded());
        assertEquals("payload", cache.get("first").getValue());

        var other = new Caching(context);
        try {
            other.addCache(cache);
            WiCache<QueueEntry<String>> legacy = other.getCache("jobs");
            assertSame(cache, legacy);
            assertSame(cache.get("first"), legacy.get("first"));
        } finally {
            other.closeReplication();
        }
    }
}
