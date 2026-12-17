import java.nio.file.Path;

import com.approok.cache.AppRookCacheConfig;
import com.approok.cache.CacheConfig;
import com.approok.cache.CacheGroup;
import com.approok.cache.QueueCacheConfig;
import com.approok.cache.WiCacheConfig;
import com.approok.core.type.CacheMode;
import com.approok.core.type.QueueCapacityMode;

@SuppressWarnings("deprecation")
public final class NewCacheConfigConsumer {

    public static void main(String[] args) throws Exception {
        LegacyCacheConfigConsumer.verifyLoadedCore(Path.of(args[0]));
        var ordinary = new CacheConfig<String>();
        var queue = new QueueCacheConfig<String>();
        WiCacheConfig<String> legacy = new LegacyCacheConfigConsumer.ExternalLegacyConfig("external");
        AppRookCacheConfig<String> ordinaryView = ordinary;
        AppRookCacheConfig<String> queueView = queue;
        AppRookCacheConfig<String> externalView = legacy;

        LegacyCacheConfigConsumer.same(legacy, externalView, "External legacy config");
        LegacyCacheConfigConsumer.equal("external", externalView.getName());
        LegacyCacheConfigConsumer.equal("cache-nodes", externalView.getCacheGroup().getNodeName());
        LegacyCacheConfigConsumer.equal("store-nodes", externalView.getStoreGroup().getNodeName());
        LegacyCacheConfigConsumer.equal(CacheMode.LOCAL, externalView.getCacheMode());
        LegacyCacheConfigConsumer.equal(10_000, externalView.getReplication().getMaxPendingEntries());

        CacheConfig<String> ordinaryFluent = ordinary.setName("ordinary").setCacheMode(CacheMode.LOCAL);
        QueueCacheConfig<String> queueFluent = queue.setName("jobs").setCacheMode(CacheMode.LOCAL)
                .setQueueSizeMode(QueueCapacityMode.HOLD_EXISTING).setMaxSize(7);
        LegacyCacheConfigConsumer.same(ordinaryView, ordinaryFluent, "Ordinary fluent config");
        LegacyCacheConfigConsumer.same(queueView, queueFluent, "Queue fluent config");
        LegacyCacheConfigConsumer.equal("ordinary", ordinaryView.getName());
        LegacyCacheConfigConsumer.equal("jobs", queueView.getName());
        LegacyCacheConfigConsumer.equal(CacheMode.LOCAL, ordinaryView.getCacheMode());
        LegacyCacheConfigConsumer.equal(CacheMode.LOCAL, queueView.getCacheMode());
        LegacyCacheConfigConsumer.verifyCreation(ordinary, queue, (ordinaryConfig, queueConfig) -> {
            AppRookCacheConfig<String> registeredOrdinary = ordinaryConfig;
            AppRookCacheConfig<?> registeredQueue = queueConfig;
            LegacyCacheConfigConsumer.same(ordinaryView, registeredOrdinary, "Registered ordinary read view");
            LegacyCacheConfigConsumer.same(queueView, registeredQueue, "Registered queue read view");
        });

        AppRookCacheConfig<String> readOnly = new ReadOnlyConfig();
        var first = readOnly.getReplication();
        first.setMaxPendingEntries(1);
        LegacyCacheConfigConsumer.check(first != readOnly.getReplication(), "New default returned a shared config");
        LegacyCacheConfigConsumer.equal(10_000, readOnly.getReplication().getMaxPendingEntries());
        System.out.println("PASS new source and creation/read identity");
    }

    public static final class ReadOnlyConfig implements AppRookCacheConfig<String> {
        @Override public String getName() { return "read-only"; }
        @Override public CacheMode getCacheMode() { return CacheMode.LOCAL; }
        @Override public CacheGroup getCacheGroup() { return null; }
        @Override public CacheGroup getStoreGroup() { return null; }
    }
}
