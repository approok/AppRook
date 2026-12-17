import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.ObjectStreamClass;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;

import com.approok.cache.Cache;
import com.approok.cache.CacheConfig;
import com.approok.cache.CacheGroup;
import com.approok.cache.CacheReplicationConfig;
import com.approok.cache.Caching;
import com.approok.cache.QueueCache;
import com.approok.cache.QueueCacheConfig;
import com.approok.cache.WiCacheConfig;
import com.approok.core.Context;
import com.approok.core.app.AppRookConfig;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.type.CacheMode;
import com.approok.core.type.QueueCapacityMode;

@SuppressWarnings("deprecation")
public final class LegacyCacheConfigConsumer {

    public static void main(String[] args) throws Exception {
        verifyLoadedCore(Path.of(args[0]));
        switch (args[1]) {
            case "linkage" -> verifyLegacyApi();
            case "write" -> exchange(Path.of(args[2]), true);
            case "read" -> exchange(Path.of(args[2]), false);
            default -> throw new IllegalArgumentException(args[1]);
        }
        System.out.println("PASS " + args[1]);
    }

    static void verifyLoadedCore(Path expected) throws Exception {
        Path actual = Path.of(CacheConfig.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        check(Files.isSameFile(expected, actual), "Unexpected Core JAR: " + actual);
        System.out.println("Core JAR: " + actual);
    }

    private static void verifyLegacyApi() {
        CacheConfig<String> ordinary = new CacheConfig<String>().setName("ordinary").setCacheMode(CacheMode.LOCAL);
        QueueCacheConfig<String> queue = new QueueCacheConfig<String>()
                .setName("jobs").setCacheMode(CacheMode.LOCAL).setQueueSizeMode(QueueCapacityMode.HOLD_EXISTING)
                .setMaxSize(7);
        check(ordinary == ordinary.setName("ordinary").setCacheMode(CacheMode.LOCAL), "Ordinary fluent identity");
        check(queue == queue.setName("jobs").setCacheMode(CacheMode.LOCAL).setMaxSize(7), "Queue fluent identity");
        verifyCreation(ordinary, queue, (normalView, queueView) -> {
            same(ordinary, normalView, "Ordinary legacy view");
            same(queue, queueView, "Queue legacy view");
        });
        WiCacheConfig<String> legacy = new ExternalLegacyConfig("external");
        equal("external", legacy.getName());
        equal(CacheMode.LOCAL, legacy.getCacheMode());
        equal("cache-nodes", legacy.getCacheGroup().getNodeName());
        equal("store-nodes", legacy.getStoreGroup().getNodeName());
        CacheReplicationConfig first = legacy.getReplication();
        equal(10_000, first.getMaxPendingEntries());
        first.setMaxPendingEntries(1);
        check(first != legacy.getReplication(), "Legacy default returned a shared replication config");
        equal(10_000, legacy.getReplication().getMaxPendingEntries());
    }

    static void verifyCreation(CacheConfig<String> ordinary, QueueCacheConfig<String> queue,
                               BiConsumer<WiCacheConfig<String>, WiCacheConfig<?>> verifyViews) {
        try (var runtime = new LocalRuntime()) {
            Caching registry = runtime.caching();
            check(registry.getCaches().isEmpty(), "The registry must start empty");
            var created = new AtomicReference<Cache<String>>();
            var jobs = new AtomicReference<QueueCache<String>>();
            registry.createOrGetCache(ordinary, cache -> setOnce(created, cache));
            registry.createOrGetQueueCache(queue, cache -> setOnce(jobs, cache));
            check(created.get() != null && jobs.get() != null, "Both creation callbacks must return a cache");
            same(ordinary, created.get().getConfig(), "Registered ordinary config");
            same(queue, jobs.get().getConfig(), "Registered queue config");
            same(created.get(), registry.getCache(ordinary.getName()), "Ordinary string lookup");
            same(jobs.get(), registry.getCache(queue.getName()), "Queue string lookup");
            same(created.get(), registry.getCache(new ExternalLegacyConfig(ordinary.getName())), "Ordinary legacy lookup");
            same(jobs.get(), registry.getCache(new ExternalLegacyConfig(queue.getName())), "Queue legacy lookup");
            equal(2, registry.getCaches().size());
            equal(null, registry.getCache("missing"));
            equal(null, registry.getCache(new ExternalLegacyConfig("missing")));
            equal(2, registry.getCaches().size());
            verifyViews.accept(created.get().getConfig(), jobs.get().getConfig());
        }
    }

    private static <T> void setOnce(AtomicReference<T> target, T value) {
        check(value != null && target.compareAndSet(null, value), "Expected exactly one non-null creation callback");
    }

    private static void exchange(Path root, boolean write) throws Exception {
        var ordinary = new CacheConfig<String>("catalog").setCacheMode(CacheMode.LOCAL)
                .setCacheGroup(CacheGroup.nodeName("reader")).setStoreGroup(CacheGroup.attribute("role", "store"))
                .setReplication(new CacheReplicationConfig().setMaxPendingEntries(37));
        ordinary.setValueType(String.class);
        var queue = new QueueCacheConfig<String>("jobs", QueueCapacityMode.HOLD_EXISTING, 23)
                .setCacheMode(CacheMode.LOCAL);
        queue.setValueType(String.class);
        exchangeOne(root, "ordinary", ordinary, write);
        exchangeOne(root, "queue", queue, write);
        exchangeOne(root, "unnamed-ordinary", new CacheConfig<>(), write);
        exchangeOne(root, "unnamed-queue", new QueueCacheConfig<>(), write);
    }

    private static void exchangeOne(Path root, String name, CacheConfig<?> expected, boolean write) throws Exception {
        Class<?> type = expected.getClass();
        long uid = type == QueueCacheConfig.class ? -1884605010116742089L : -6285602475301626631L;
        equal(uid, ObjectStreamClass.lookup(type).getSerialVersionUID());
        Path java = root.resolve(name + ".ser");
        Path json = root.resolve(name + ".json");
        if (write) {
            try (var out = new ObjectOutputStream(Files.newOutputStream(java))) {
                out.writeObject(expected);
            }
            Files.writeString(json, Json.encode(expected));
            return;
        }
        try (var in = new ObjectInputStream(Files.newInputStream(java))) {
            verifyFields(expected, in.readObject());
        }
        String encoded = Files.readString(json);
        equal(new JsonObject(Json.encode(expected)).toMap(), new JsonObject(encoded).toMap());
        verifyFields(expected, Json.decodeValue(encoded, type));
    }

    private static void verifyFields(CacheConfig<?> expected, Object value) {
        equal(expected.getClass(), value.getClass());
        CacheConfig<?> actual = (CacheConfig<?>) value;
        equal(expected.getName(), actual.getName());
        equal(expected.getCacheMode(), actual.getCacheMode());
        equal(expected.getValueType(), actual.getValueType());
        equal(Json.encode(expected.getCacheGroup()), Json.encode(actual.getCacheGroup()));
        equal(Json.encode(expected.getStoreGroup()), Json.encode(actual.getStoreGroup()));
        equal(Json.encode(expected.getReplication()), Json.encode(actual.getReplication()));
        equal(expected.getPartitioning(), actual.getPartitioning());
        if (expected instanceof QueueCacheConfig<?> queue) {
            var actualQueue = (QueueCacheConfig<?>) actual;
            equal(queue.getQueueSizeMode(), actualQueue.getQueueSizeMode());
            equal(queue.getMaxSize(), actualQueue.getMaxSize());
        }
    }

    static void same(Object expected, Object actual, String label) {
        check(expected == actual, label + " must retain identity");
    }

    static void equal(Object expected, Object actual) {
        check(Objects.equals(expected, actual), "Expected " + expected + " but got " + actual);
    }

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public record ExternalLegacyConfig(String name) implements WiCacheConfig<String> {
        @Override public String getName() { return name; }
        @Override public CacheMode getCacheMode() { return CacheMode.LOCAL; }
        @Override public CacheGroup getCacheGroup() { return CacheGroup.nodeName("cache-nodes"); }
        @Override public CacheGroup getStoreGroup() { return CacheGroup.nodeName("store-nodes"); }
        @Override public CacheReplicationConfig getReplication() { return WiCacheConfig.super.getReplication(); }
    }

    private static final class LocalRuntime extends Context implements AutoCloseable {
        private final Caching registry;

        LocalRuntime() {
            super(localSettings());
            setId("local");
            setName("local");
            registry = new Caching(this);
        }

        @Override public Caching caching() { return registry; }

        @Override public void close() {
            try {
                registry.closeReplication();
            } finally {
                var workers = getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS);
                var context = getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS);
                workers.syncUninterruptibly();
                context.syncUninterruptibly();
            }
        }

        private static AppRookConfig localSettings() {
            var settings = new AppRookConfig();
            settings.setContextThreadCount(1);
            settings.setWorkerThreadCount(1);
            return settings;
        }
    }
}
