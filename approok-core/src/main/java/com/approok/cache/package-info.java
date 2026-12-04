/**
 * Named local and distributed caches and bounded queue caches. Acquire an instance
 * from {@link com.approok.cache.Caching}, use asynchronous results for writes and
 * routed reads, and configure store membership and durability before creation.
 * Use the snapshot service for immutable published views.
 * {@snippet :
 * import com.approok.cache.CacheConfig;
 * import com.approok.cache.Caching;
 * import com.approok.core.type.CacheMode;
 *
 * static void createLocalCache(Caching caching) {
 *     var config = new CacheConfig<String>("catalog").setCacheMode(CacheMode.LOCAL);
 *     caching.createOrGetCache(config, cache -> cache.put("A42", "ready")
 *             .onFailure(System.err::println));
 * }
 * }
 */
package com.approok.cache;
