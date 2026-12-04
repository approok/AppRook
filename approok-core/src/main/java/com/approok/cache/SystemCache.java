package com.approok.cache;

import com.approok.core.json.JsonObject;
import com.approok.core.type.CacheMode;
import com.approok.core.type.NodeType;

/** Names the caches reserved for framework services. */
public class SystemCache {

	/** Creates the holder for system cache name constants. */
	public SystemCache() {
	}

	/** Cache system auth provider managed tokens. */
	public static final String CACHE_SYSTEM_AUTH_PROVIDER_MANAGED_TOKENS = "cache-system-auth-provider-managed-tokens";

	/** Cache system auth provider captcha. */
	public static final String CACHE_SYSTEM_AUTH_PROVIDER_CAPTCHA = "cache-system-auth-provider-captcha";

	/** Cache system auth provider OTP. */
	public static final String CACHE_SYSTEM_AUTH_PROVIDER_OTP = "cache-system-auth-provider-otp";

	/** Cache system event bus consumers. */
	public static final String CACHE_SYSTEM_EVENTBUS_CONSUMERS = "cache-system-eventbus-consumers";

	/** Cache system event bus consumer queue. */
	public static final String CACHE_SYSTEM_EVENTBUS_CONSUMER_QUEUE = "cache-system-eventbus-consumer-queue-";

	/** Cache log. */
	public static final String CACHE_LOG = "cache-log-";

	/** Cache system locks. */
	public static final String CACHE_SYSTEM_LOCKS = "cache-system-locks";

	/** Cache HTTP discovery node cache. */
	public static final String CACHE_HTTP_DISCOVERY_NODE_CACHE = "CACHE_HTTP_DISCOVERY_NODE_CACHE";

	/**
	 * Returns the default log cache.
	 *
	 * @param name name
	 * @return the default log cache
	 */
	public CacheConfig< JsonObject> getDefaultLogCache(String name) {
		return new CacheConfig< JsonObject>(name).setCacheMode(CacheMode.LOCAL)
				.setCacheGroup(CacheGroup.nodeType(NodeType.LoggingApp));
	}

	
}
