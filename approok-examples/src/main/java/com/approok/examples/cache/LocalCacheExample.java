package com.approok.examples.cache;

import com.approok.cache.Cache;
import com.approok.cache.CacheConfig;
import com.approok.cache.query.expr.Q;
import com.approok.core.app.EventBusApplication;
import com.approok.core.async.Promise;
import com.approok.core.type.CacheMode;
import com.approok.examples.support.ExampleSupport;

/** Stores and queries inventory quantities in a local AppRook cache. */
public final class LocalCacheExample {
    private LocalCacheExample() {
    }

    /**
     * Creates a typed in-memory cache, reads and updates stock, and removes an entry by key.
     *
     * @param args unused command-line arguments
     * @throws Exception if deployment, a cache operation, or shutdown fails
     */
    public static void main(String[] args) throws Exception {
        var app = new EventBusApplication("local-cache-example", ExampleSupport.appRookConfig());
        try {
            ExampleSupport.deploy(app);

            var config = new CacheConfig<Integer>("stock").setCacheMode(CacheMode.LOCAL);
            config.setValueType(Integer.class);
            Promise<Cache<Integer>> created = Promise.promise();
            app.caching().createOrGetCache(config, created::complete);
            Cache<Integer> stock = ExampleSupport.await(created.future());

            ExampleSupport.await(stock.put("pencils", 3));
            ExampleSupport.await(stock.put("notebooks", 12));
            System.out.println("Pencils in stock = " + stock.get("pencils"));

            var lowStock = stock.localQuery((item, quantity) -> quantity < 5);
            System.out.println("Items with fewer than five in stock = " + lowStock);

            // The result of a local put is the value that was stored before the write.
            int previousQuantity = ExampleSupport.await(stock.put("pencils", 8));
            System.out.printf("Pencils restocked from %d to %d%n", previousQuantity, stock.get("pencils"));

            var removed = ExampleSupport.await(stock.remove(Q.key().eq("pencils").end()));
            System.out.println("Removed keys = " + removed);
            System.out.println("Pencil lookup after removal = " + stock.get("pencils"));
        } finally {
            ExampleSupport.shutdown(app);
        }
    }
}
