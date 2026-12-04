package com.approok.cache;

import com.approok.core.type.CacheMode;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Settings used when registering an ordinary cache. A newly created configuration uses
 * replicated mode by default. Choose a local cache for node-local mappings or a store
 * group to restrict which cluster members retain copies.
 * @param <V> cache value type
 * @author muharrem ugurelli
 */ 
public class CacheConfig< V> implements WiCacheConfig<V> {

	private static final long serialVersionUID = -6285602475301626631L;
	/** Name. */
	private String name;
	/** Cache placement mode. */
	private CacheMode cacheMode = CacheMode.REPLICATED;
	/** Group that participates in the cache. */
	private CacheGroup cacheGroup;
	/** Group eligible to store entries. */
	private CacheGroup storeGroup;
	/** Value type. */
	protected Class<V> valueType;
	/** Replication. */
	private CacheReplicationConfig replication = new CacheReplicationConfig();
	/** Optional partition placement and replication settings for this cache. */
	private PartitioningConfig partitioning;

	/** {@return the optional real partitioning configuration for placement planning} */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public PartitioningConfig getPartitioning() { return partitioning; }

	/**
	 * Sets options for the partition placement planner.
	 * @param value options or null to leave real partitioning disabled
	 * @return this configuration
	 */
	public CacheConfig<V> setPartitioning(PartitioningConfig value) {
		partitioning = value;
		return this;
	}

	static void requireLegacyPlacement(WiCacheConfig<?> config) {
		if (config instanceof CacheConfig<?> cache && cache.partitioning != null && cache.partitioning.isEnabled())
			throw new UnsupportedOperationException("Use Caching.openPartitionedCache for published partition data.");
	}

	@Override
	public CacheReplicationConfig getReplication() { return replication == null ? new CacheReplicationConfig() : replication; }
	/**
	 * Sets the replication settings used by the cache.
	 * @param replication non-null delivery settings
	 * @return this configuration
	 */
	public CacheConfig<V> setReplication(CacheReplicationConfig replication) {
		this.replication = java.util.Objects.requireNonNull(replication);
		return this;
	}

	/** Creates cache settings before a name has been assigned. */
	public CacheConfig() {
		
	}
	
	/**
	 * Creates named settings with {@code Object} as the default value class.
	 * @param name cache name
	 */
	@SuppressWarnings("unchecked")
	public CacheConfig(String name) {
		this.valueType = (Class<V>) Object.class;
		this.setName(name);

	}

	/**
	 * {@return the configured cache name, or {@code null} until one is set}
	 */
	public String getName() {
		return name;
	}

	/**
	 * Names the cache before it is registered.
	 *
	 * @param name the name used to look up the cache
	 * @return this configuration
	 */
	public CacheConfig<V> setName(String name) {
		this.name = name;
		return this;
	}

	/**
	 * {@return the configured placement mode, which starts as {@link CacheMode#REPLICATED}}
	 */
	public CacheMode getCacheMode() {
		return cacheMode;
	}

	/**
	 * Selects the storage mode before creating the cache.
	 * @param cacheMode placement mode
	 * @return this configuration
	 */
	public CacheConfig<V> setCacheMode(CacheMode cacheMode) {
		this.cacheMode = cacheMode;
		return this;
	}

	/**
	 * {@return the group configured to participate in the cache, or {@code null} when unset}
	 */
	public CacheGroup getCacheGroup() {
		return cacheGroup;
	}

	/**
	 * Sets the group that participates in the cache.
	 *
	 * @param cacheGroup new group that participates in the cache
	 * @return this cache configuration
	 */
	public CacheConfig<V> setCacheGroup(CacheGroup cacheGroup) {
		this.cacheGroup = cacheGroup;
		return this;
	}



	/**
	 * {@return the value class configured for this cache}
	 */
	public Class<V> getValueType() {
		return valueType;
	}

	/**
	 * Changes the Java class recorded for cache values.
	 *
	 * @param valueType the class for values stored in this cache
	 */
	public void setValueType(Class<V> valueType) {
		this.valueType = valueType;
	}

	/**
	 * {@return the group configured to store entries, or {@code null} when unset}
	 */
	public CacheGroup getStoreGroup() {
		return storeGroup;
	}

	/**
	 * Sets the group eligible to store entries.
	 *
	 * @param storeGroup new group eligible to store entries
	 * @return this cache configuration
	 */
	public CacheConfig< V> setStoreGroup(CacheGroup storeGroup) {
		this.storeGroup = storeGroup;
		return this;
	}

}
