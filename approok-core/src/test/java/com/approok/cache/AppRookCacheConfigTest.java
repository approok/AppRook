package com.approok.cache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.Serializable;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import com.approok.core.async.Handler;
import com.approok.core.type.CacheMode;

class AppRookCacheConfigTest {

    @Test
    void exposesTheReadInterfaceThroughTheExistingConfigTypes() throws Exception {
        Class<?> readType = Class.forName("com.approok.cache.AppRookCacheConfig");
        assertTrue(readType.isInterface());
        assertTrue(Modifier.isPublic(readType.getModifiers()));
        assertEquals(1, readType.getTypeParameters().length);
        assertTrue(Arrays.asList(readType.getInterfaces()).contains(Serializable.class));
        assertTrue(Arrays.asList(WiCacheConfig.class.getInterfaces()).contains(readType));
        assertTrue(Arrays.asList(WiCacheConfig.class.getInterfaces()).contains(Serializable.class));
        assertReadMethods(readType);
        assertReadMethods(WiCacheConfig.class);

        Deprecated legacy = WiCacheConfig.class.getDeclaredAnnotation(Deprecated.class);
        assertNotNull(legacy);
        assertEquals("1.0.0", legacy.since());
        assertFalse(legacy.forRemoval());

        assertConfigView(readType, new CacheConfig<String>());
        assertConfigView(readType, new QueueCacheConfig<String>());

        Set<String> registrationNames = Set.of("createOrGetCache", "createOrGetQueueCache", "createCache", "addCache");
        assertTrue(Arrays.stream(Caching.class.getMethods())
                .filter(method -> registrationNames.contains(method.getName()))
                .noneMatch(method -> Arrays.asList(method.getParameterTypes()).contains(readType)),
                "The read interface must not be a creation or registration parameter");
    }

    @Test
    void retainsTheExistingCreationRegistrationAndLookupDescriptors() throws Exception {
        assertDescriptor("createOrGetCache", "(Lcom/approok/cache/CacheConfig;Lcom/approok/core/async/Handler;)V",
                CacheConfig.class, Handler.class);
        assertDescriptor("createOrGetQueueCache",
                "(Lcom/approok/cache/QueueCacheConfig;Lcom/approok/core/async/Handler;)V",
                QueueCacheConfig.class, Handler.class);
        assertDescriptor("createCache", "(Lcom/approok/cache/WiCache;Lcom/approok/core/async/Handler;)V",
                WiCache.class, Handler.class);
        assertDescriptor("addCache", "(Lcom/approok/cache/WiCache;)V", WiCache.class);
        assertDescriptor("getCache", "(Lcom/approok/cache/WiCacheConfig;)Ljava/lang/Object;", WiCacheConfig.class);
        assertDescriptor("getCache", "(Ljava/lang/String;)Lcom/approok/cache/WiCache;", String.class);
        assertEquals(WiCacheConfig.class, Cache.class.getDeclaredMethod("getConfig").getReturnType());
    }

    private static void assertReadMethods(Class<?> type) throws Exception {
        assertEquals(Set.of("getReplication", "getCacheGroup", "getStoreGroup", "getCacheMode", "getName"),
                Arrays.stream(type.getDeclaredMethods()).map(Method::getName).collect(Collectors.toSet()));
        assertEquals(5, type.getDeclaredMethods().length);
        assertEquals(CacheGroup.class, type.getDeclaredMethod("getCacheGroup").getReturnType());
        assertEquals(CacheGroup.class, type.getDeclaredMethod("getStoreGroup").getReturnType());
        assertEquals(CacheMode.class, type.getDeclaredMethod("getCacheMode").getReturnType());
        assertEquals(String.class, type.getDeclaredMethod("getName").getReturnType());
        Method replication = type.getDeclaredMethod("getReplication");
        assertEquals(CacheReplicationConfig.class, replication.getReturnType());
        assertTrue(replication.isDefault());
    }

    private static void assertConfigView(Class<?> readType, CacheConfig<String> config) throws Exception {
        Object view = readType.cast(config);
        assertSame(config, view);
        assertSame(config, config.setName("updated").setCacheMode(CacheMode.LOCAL));
        assertEquals("updated", readType.getMethod("getName").invoke(view));
        assertEquals(CacheMode.LOCAL, readType.getMethod("getCacheMode").invoke(view));
        assertSame(config.getReplication(), readType.getMethod("getReplication").invoke(view));
    }

    private static void assertDescriptor(String name, String expected, Class<?>... parameters) throws Exception {
        Method method = Caching.class.getMethod(name, parameters);
        assertEquals(expected, MethodType.methodType(method.getReturnType(), method.getParameterTypes())
                .descriptorString());
    }
}
