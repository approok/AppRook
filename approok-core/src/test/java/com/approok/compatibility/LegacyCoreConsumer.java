package com.approok.compatibility;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import com.approok.cache.CacheConfig;
import com.approok.cache.Caching;
import com.approok.cache.WiCache;
import com.approok.cache.WiCacheConfig;
import com.approok.core.WiRetry;
import com.approok.core.app.WiApplication;
import com.approok.core.app.WiLabsConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.doc.CompactDocument;
import com.approok.core.doc.WiDocument;
import com.approok.core.threading.WiRunnable;
import com.approok.core.threading.WiThread;
import com.approok.core.threading.WiThreadFactory;
import com.approok.core.type.CacheMode;
import com.approok.core.utils.WiUUID;

/**
 * Compile this consumer against the baseline Core JAR, then run the same classes
 * with the candidate JAR on the classpath and its path as the sole argument.
 */
@SuppressWarnings("deprecation")
public final class LegacyCoreConsumer {
    public static void main(String[] args) throws Exception {
        Path expected = Path.of(args[0]);
        for (Class<?> type : new Class<?>[] { WiApplication.class, WiLabsConfig.class, WiRetry.class,
                WiDocument.class, WiRunnable.class, WiThread.class, WiThreadFactory.class, WiUUID.class,
                WiCache.class, WiCacheConfig.class }) {
            Path actual = Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI());
            check(Files.isSameFile(expected, actual), type.getName() + " loaded from " + actual);
        }
        verify();
        System.out.println("PASS legacy Core consumer with " + expected);
    }

    private static void verify() throws Exception {
        String key = WiUUID.toHex(new byte[] { 0, (byte) 0xff });
        check("00ff".equals(key), "Legacy hexadecimal rendering");
        WiDocument document = new CompactDocument(new String[] { "id" }, new Object[] { key }, 1);
        var received = new AtomicReference<Object>();
        WiRunnable<Object> task = new WiRunnable<>() {
            @Override public void run() { received.set(getData()); }
        };
        WiThreadFactory factory = new WiThreadFactory() {
            @Override public Thread newThread(WiRunnable<Object> target, Object payload) {
                return super.newThread(target, payload);
            }
        };
        Thread worker = factory.newThread(task, document.get("id"));
        check(worker instanceof WiThread thread && thread.isWorker(), "Legacy worker type");
        check("wi-thread-0".equals(worker.getName()) && !worker.isDaemon(), "Legacy worker settings");
        worker.start();
        worker.join(5000);
        check(!worker.isAlive() && key.equals(received.get()), "Legacy worker payload");

        var config = new WiLabsConfig();
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        try (var app = new LocalApplication(config)) {
            check(app.getWiLabsConfig() == config, "Legacy application config");
            var done = new CompletableFuture<AsyncResult<String>>();
            WiRetry<String> retry = new WiRetry<>() {
                @Override public void onComplate(Handler<AsyncResult<String>> handler) {
                    super.onComplate(handler);
                }
                @Override public void run() { complete(key); }
            };
            app.retry(retry, done::complete, 1, 1);
            check(key.equals(done.get(5, TimeUnit.SECONDS).result()), "Legacy retry callback");

            var settings = new CacheConfig<String>("items").setCacheMode(CacheMode.LOCAL);
            var created = new AtomicReference<WiCache<String>>();
            app.caching().createOrGetCache(settings, created::set);
            WiCache<String> cache = app.caching().getCache("items");
            check(cache != null && cache == created.get(), "Legacy cache lookup");
            WiCacheConfig<String> view = cache.getConfig();
            check(view == settings, "Legacy cache config");
            check(cache.put(key, "ready").succeeded() && "ready".equals(cache.get(key)), "Legacy local cache");
        }
    }

    private static void check(boolean passed, String message) {
        if (!passed) throw new AssertionError(message);
    }

    private static final class LocalApplication extends WiApplication implements AutoCloseable {
        LocalApplication(WiLabsConfig config) {
            super("legacy-consumer", config);
            caching = new Caching(this);
        }

        @Override public void initAttributes(Map<String, Object> attributes) {}

        @Override public void close() {
            try {
                caching().closeReplication();
            } finally {
                var workers = getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS);
                var loops = getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS);
                workers.syncUninterruptibly();
                loops.syncUninterruptibly();
            }
        }
    }
}
