import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import com.approok.cache.Cache;
import com.approok.cache.CacheConfig;
import com.approok.core.app.AppRookConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.type.CacheMode;

public final class MenuPriceCache {
    public static void main(String[] args) throws Exception {
        var config = AppRookConfig.defaultConfig();
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        var app = new EventBusApplication("coffee-menu", config);
        app.setClusterConfig(new ClusterConfig("local"));
        app.setClustered(false);

        try {
            MenuPriceCache.<EventBusApplication>awaitResult(app::deploy);
            var cacheConfig = new CacheConfig<Integer>("menu-prices").setCacheMode(CacheMode.LOCAL);
            cacheConfig.setValueType(Integer.class);
            var ready = new CompletableFuture<Cache<Integer>>();
            app.caching().createOrGetCache(cacheConfig, ready::complete);
            var prices = ready.get(10, TimeUnit.SECONDS);

            var menu = new Menu();
            checkRequest("First request", prices, menu);
            checkRequest("Second request", prices, menu);
        } finally {
            try {
                MenuPriceCache.<Void>awaitResult(app::stopApplication);
            } finally {
                var context = app.getContextEventLoopGroup().shutdownGracefully(0, 10, TimeUnit.SECONDS);
                var workers = app.getWorkerEventLoopGroup().shutdownGracefully(0, 10, TimeUnit.SECONDS);
                context.get(10, TimeUnit.SECONDS);
                workers.get(10, TimeUnit.SECONDS);
            }
        }
    }

    private static int priceFor(String drink, Cache<Integer> prices, Menu menu) throws Exception {
        Integer cached = prices.get(drink);
        if (cached != null) {
            return cached;
        }

        int cents = menu.readPrice(drink);
        MenuPriceCache.<Integer>awaitResult(prices.put(drink, cents)::onComplete);
        return cents;
    }

    private static void checkRequest(String label, Cache<Integer> prices, Menu menu) throws Exception {
        int readsBefore = menu.reads;
        int cents = priceFor("espresso", prices, menu);
        String outcome = menu.reads == readsBefore ? "cache hit" : "cache miss";
        System.out.printf("%s (%s) = %d cents, menu reads = %d%n", label, outcome, cents, menu.reads);
        if (cents != 250 || menu.reads != 1) {
            throw new IllegalStateException(label + " should return 250 cents with one total menu read.");
        }
    }

    private static final class Menu {
        private final Map<String, Integer> prices = Map.of("espresso", 250);
        private int reads;

        int readPrice(String drink) {
            reads++;
            return prices.get(drink);
        }
    }

    private static <T> T awaitResult(Consumer<Handler<AsyncResult<T>>> operation) throws Exception {
        var done = new CompletableFuture<T>();
        operation.accept(result -> {
            if (result.succeeded()) {
                done.complete(result.result());
            } else {
                done.completeExceptionally(result.cause());
            }
        });
        return done.get(10, TimeUnit.SECONDS);
    }
}
