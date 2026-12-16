import com.approok.cache.Cache;
import com.approok.cache.Caching;
import com.approok.core.async.Handler;

final class RejectReadOnlyCacheCreation {
    void create(Caching registry, NewCacheConfigConsumer.ReadOnlyConfig config, Handler<Cache<String>> callback) {
        registry.createOrGetCache(config, callback);
    }
}
