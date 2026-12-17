import com.approok.cache.Caching;
import com.approok.cache.QueueCache;
import com.approok.core.async.Handler;

final class RejectReadOnlyQueueCreation {
    void create(Caching registry, NewCacheConfigConsumer.ReadOnlyConfig config, Handler<QueueCache<String>> callback) {
        registry.createOrGetQueueCache(config, callback);
    }
}
