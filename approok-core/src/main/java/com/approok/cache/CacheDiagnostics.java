package com.approok.cache;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

import com.approok.core.cluster.ClusterNode;
import com.approok.core.type.CacheMode;

/** Observes local map cache placement, size, and replication outboxes without reading cache entries. */
public final class CacheDiagnostics {
	private CacheDiagnostics() {}

	/**
	 * Returns the diagnostic topic for a member.
	 *
	 * @param nodeId the node identifier
	 * @return the cache diagnostics topic for the target node
	 */
	public static String topic(String nodeId) {
		return nodeId + "-cache-inspection";
	}

	/**
	 * Samples all map caches or a single name when supplied.
	 *
	 * @param caching the cache registry to inspect
	 * @param name the name of the resource
	 * @return a snapshot of matching cache and replication state
	 */
	public static NodeSample sample(Caching caching, String name) {
		String nodeId = caching.getContext().id();
		long observedAt = System.currentTimeMillis();
		Stream<WiCache<?>> caches = name == null ? caching.getCaches().values().stream()
				: Stream.ofNullable(caching.getCaches().get(name));
		List<CacheSample> observations = caches
				.filter(cache -> cache instanceof Cache<?> && !(cache instanceof QueueCache<?>))
				.map(cache -> describe(caching, (Cache<?>) cache, nodeId))
				.sorted(Comparator.comparing(CacheSample::name))
				.toList();
		return new NodeSample(nodeId, observedAt, observations);
	}

	private static CacheSample describe(Caching caching, Cache<?> cache, String nodeId) {
		CacheMode mode = cache.getConfig().getCacheMode();
		boolean localOnly = caching.getCluster() == null || mode == CacheMode.LOCAL;
		List<String> stores = localOnly ? List.of(nodeId)
				: caching.getStoreNodes(cache, true).stream().map(ClusterNode::id).sorted().toList();
		Long count = stores.contains(nodeId) ? cache.store().mappingCount() : null;
		String primary = localOnly ? nodeId : cache.getPrimaryNodeId();
		long pending = 0;
		long blocked = 0;
		for (CacheRemoteQueueEntry entry : cache.remoteQueueEntries().values()) {
			pending++;
			if (entry.isBlocked()) {
				blocked++;
			}
		}
		return new CacheSample(cache.getName(), mode, localOnly, primary, cache.getPrimaryTerm(),
				localOnly || (Objects.equals(primary, nodeId) && cache.isPrimaryReady()), stores, count,
				cache.durableStore != null, pending, blocked);
	}

	/**
	 * A local registry sample and its observation time in epoch milliseconds.
	 *
	 * @param nodeId the node identifier
	 * @param observedAt the observation time in epoch milliseconds
	 * @param caches the reported caches
	 */
	public record NodeSample(String nodeId, long observedAt, List<CacheSample> caches) {}

	/**
	 * A cache sample from one member with its eligible stores and local outbox counts.
	 *
	 * @param name the name of the resource
	 * @param mode the placement mode of the cache or queue
	 * @param localOnly whether the cache is restricted to the local node
	 * @param primaryNodeId the node identifier of the current primary
	 * @param primaryTerm the current primary leadership term
	 * @param primaryReady whether the primary is ready to serve operations
	 * @param storeNodeIds the identifiers of the nodes that store entries for the cache
	 * @param entryCount the number of entries in the cache
	 * @param durable whether the cache uses durable storage
	 * @param pendingEntries the number of replication entries awaiting delivery
	 * @param blockedEntries the number of blocked replication entries
	 */
	public record CacheSample(String name, CacheMode mode, boolean localOnly, String primaryNodeId, long primaryTerm,
			boolean primaryReady, List<String> storeNodeIds, Long entryCount, boolean durable,
			long pendingEntries, long blockedEntries) {}
}
