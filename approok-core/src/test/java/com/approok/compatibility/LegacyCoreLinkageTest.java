package com.approok.compatibility;

import static java.lang.invoke.MethodType.methodType;

import java.lang.invoke.MethodHandles;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.approok.cache.Caching;
import com.approok.cache.WiCache;
import com.approok.cache.WiCacheConfig;
import com.approok.core.Context;
import com.approok.core.WiRetry;
import com.approok.core.app.WiApplication;
import com.approok.core.app.WiLabsConfig;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.doc.WiDocument;
import com.approok.core.json.JsonObject;
import com.approok.core.threading.WiRunnable;
import com.approok.core.threading.WiThread;
import com.approok.core.threading.WiThreadFactory;
import com.approok.core.threading.WorkerLoopGroup;
import com.approok.core.utils.WiUUID;

/**
 * Resolve the JVM descriptors a legacy consumer links against, including erased
 * parameters and return types. Keep this test independent of the new type names.
 */
@SuppressWarnings("deprecation")
class LegacyCoreLinkageTest {
    private static final MethodHandles.Lookup PUBLIC = MethodHandles.publicLookup();

    @Test
    void legacySourceConsumerRunsAgainstThisBuild() throws Exception {
        Path core = Path.of(Context.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        LegacyCoreConsumer.main(new String[] { core.toString() });
    }

    @Test
    void identifiersAndDocuments() throws ReflectiveOperationException {
        PUBLIC.findConstructor(WiUUID.class, methodType(void.class));
        PUBLIC.findStatic(WiUUID.class, "randomUUID", methodType(UUID.class));
        PUBLIC.findStatic(WiUUID.class, "timeBasedUUID", methodType(UUID.class));
        PUBLIC.findStatic(WiUUID.class, "getUniqKey", methodType(String.class));
        PUBLIC.findStatic(WiUUID.class, "toHex", methodType(String.class, byte[].class));
        PUBLIC.findVirtual(WiDocument.class, "get", methodType(Object.class, String.class));
        PUBLIC.findVirtual(WiDocument.class, "fieldNames", methodType(Set.class));
        PUBLIC.findVirtual(WiDocument.class, "toJsonObject", methodType(JsonObject.class));
    }

    @Test
    void workersAndFactories() throws ReflectiveOperationException {
        PUBLIC.findConstructor(WiRunnable.class, methodType(void.class));
        PUBLIC.findConstructor(WiRunnable.class, methodType(void.class, Object.class));
        PUBLIC.findVirtual(WiRunnable.class, "getData", methodType(Object.class));
        PUBLIC.findVirtual(WiRunnable.class, "setData", methodType(void.class, Object.class));
        PUBLIC.findConstructor(WiThread.class, methodType(void.class, Runnable.class, String.class));
        PUBLIC.findConstructor(WiThread.class, methodType(void.class, Runnable.class, String.class, boolean.class));
        PUBLIC.findConstructor(WiThread.class,
                methodType(void.class, WiRunnable.class, String.class, Object.class, boolean.class));
        PUBLIC.findVirtual(WiThread.class, "isWorker", methodType(boolean.class));
        PUBLIC.findVirtual(WiThread.class, "setWorker", methodType(void.class, boolean.class));
        PUBLIC.findConstructor(WiThreadFactory.class, methodType(void.class));
        PUBLIC.findConstructor(WiThreadFactory.class, methodType(void.class, String.class));
        PUBLIC.findVirtual(WiThreadFactory.class, "newThread", methodType(Thread.class, Runnable.class));
        PUBLIC.findVirtual(WiThreadFactory.class, "newThread", methodType(Thread.class, WiRunnable.class, Object.class));
        PUBLIC.findConstructor(WorkerLoopGroup.class,
                methodType(void.class, WiThreadFactory.class, int.class, WiRunnable.class));
    }

    @Test
    void applicationAndRetryCallbacks() throws ReflectiveOperationException {
        PUBLIC.findConstructor(WiLabsConfig.class, methodType(void.class));
        PUBLIC.findStatic(WiLabsConfig.class, "defaultConfig", methodType(WiLabsConfig.class));
        PUBLIC.findConstructor(WiApplication.class, methodType(void.class, String.class, WiLabsConfig.class));
        PUBLIC.findVirtual(WiApplication.class, "getWiLabsConfig", methodType(WiLabsConfig.class));
        PUBLIC.findVirtual(WiApplication.class, "setWiLabsConfig", methodType(void.class, WiLabsConfig.class));
        PUBLIC.findConstructor(WiRetry.class, methodType(void.class));
        PUBLIC.findVirtual(WiRetry.class, "onComplate", methodType(void.class, Handler.class));
        PUBLIC.findVirtual(WiRetry.class, "complete", methodType(void.class, Object.class));
        PUBLIC.findVirtual(WiRetry.class, "fail", methodType(void.class, Throwable.class));
        PUBLIC.findVirtual(Context.class, "retry", methodType(long.class, WiRetry.class, Handler.class, int.class, int.class));
    }

    @Test
    void cacheLookupsAndOperations() throws ReflectiveOperationException {
        PUBLIC.findVirtual(Caching.class, "getCache", methodType(WiCache.class, String.class));
        PUBLIC.findVirtual(Caching.class, "getCache", methodType(Object.class, WiCacheConfig.class));
        PUBLIC.findVirtual(Caching.class, "addCache", methodType(void.class, WiCache.class));
        PUBLIC.findVirtual(WiCache.class, "getConfig", methodType(WiCacheConfig.class));
        PUBLIC.findVirtual(WiCache.class, "get", methodType(Object.class, Object.class));
        PUBLIC.findVirtual(WiCache.class, "put", methodType(Future.class, Object.class, Object.class));
    }
}
