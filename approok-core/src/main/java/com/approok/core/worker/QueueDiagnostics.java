package com.approok.core.worker;

import static java.util.concurrent.TimeUnit.MILLISECONDS;

import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

import com.approok.cache.Cache;
import com.approok.cache.QueueCache;
import com.approok.cache.WiCache;
import com.approok.cache.query.aggregate.AggregateOptions;
import com.approok.cache.query.expr.Q;
import com.approok.core.Context;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.type.CacheMode;
import com.approok.core.type.QueueCapacityMode;
import com.approok.core.type.QueueEntryStatus;

/** Samples queue registrations and worker counters without returning entries or payloads. */
public final class QueueDiagnostics {
	private static final long REMOTE_LOAD_TIMEOUT_MS = 1000;

	private QueueDiagnostics() {}

	/**
	 * Returns the diagnostic topic for one node.
	 *
	 * @param nodeId the node identifier
	 * @return the queue diagnostics topic for the target node
	 */
	public static String topic(String nodeId) {
		return nodeId + "-queue-inspection";
	}

	/**
	 * Samples all queues, or only the selected cache name or worker instance.
	 *
	 * @param context the AppRook runtime context
	 * @param cacheName the cache name used to select entries
	 * @param workerId the identifier of the queue worker
	 * @return a future for the queue and worker snapshot
	 */
	public static CompletableFuture<NodeSample> sample(Context context, String cacheName, String workerId) {
		long observedAt = System.currentTimeMillis();
		List<QueueCacheSample> queues = workerId != null ? List.of() : queueCaches(context, cacheName);
		var storeLoads = new IdentityHashMap<Cache<?>, CompletableFuture<Load>>();
		var reads = cacheName != null ? List.<CompletableFuture<WorkerSample>>of() : context.queueManager().workers().stream()
				.filter(worker -> workerId == null || workerId.equals(worker.instanceId()))
				.map(worker -> worker(context, worker, storeLoads)).toList();
		return CompletableFuture.allOf(reads.toArray(CompletableFuture<?>[]::new))
				.thenApply(ignored -> new NodeSample(context.id(), observedAt, queues,
						reads.stream().map(CompletableFuture::join).filter(Objects::nonNull).toList()));
	}

	private static List<QueueCacheSample> queueCaches(Context context, String name) {
		var registry = context.caching();
		Stream<WiCache<?>> caches = name == null ? registry.getCaches().values().stream()
				: Stream.ofNullable(registry.getCaches().get(name));
		return caches.filter(QueueCache.class::isInstance).map(cache -> {
			var queue = (QueueCache<?>) cache;
			var config = queue.getConfig();
			boolean local = registry.getCluster() == null || config.getCacheMode() == CacheMode.LOCAL;
			List<String> stores = local ? List.of(context.id())
					: registry.getStoreNodes(queue, true).stream().map(ClusterNode::id).sorted().toList();
			return new QueueCacheSample(queue.getName(), config.getCacheMode(), local,
					local ? context.id() : queue.getPrimaryNodeId(), queue.getPrimaryTerm(), stores,
					stores.contains(context.id()) ? queue.store().mappingCount() : null, config.getMaxSize(),
					config.getQueueSizeMode());
		}).toList();
	}

	private static CompletableFuture<WorkerSample> worker(Context context, QueueWorker<?> worker,
			Map<Cache<?>, CompletableFuture<Load>> storeLoads) {
		QueueWorkerCache<?> queue = worker.getQueueCache();
		Cache<?> cache = queue == null ? null : queue.getCache();
		if (cache == null) {
			return CompletableFuture.completedFuture(null);
		}
		return storeLoads.computeIfAbsent(cache, store -> load(context, store)).thenApply(load ->
				new WorkerSample(worker.instanceId(), worker.getName(), cache.getName(),
				cache.getConfig().getCacheMode(), worker.getParallelProcessCount(), worker.getPeriod(), worker.getTimeOut(),
				load, queue.getNumberOfFinished().get(), queue.getNumberOfFailed().get()));
	}

	private static CompletableFuture<Load> load(Context context, Cache<?> cache) {
		var registry = context.caching();
		if (registry.getCluster() == null || registry.isStoreNode(cache)) {
			long waiting = 0;
			long running = 0;
			for (Object value : cache.store().values()) {
				if (value instanceof AbstractQueueEntry entry) {
					QueueEntryStatus status = entry.getStatus();
					if (status == QueueEntryStatus.NEW) waiting++;
					if (status == QueueEntryStatus.IN_PROCESS) running++;
				}
			}
			return CompletableFuture.completedFuture(new Load(context.id(), waiting, running));
		}
		String primary = cache.getPrimaryNodeId();
		String target = registry.getStoreNodes(cache, false).stream()
				.filter(node -> node.getComSocket() != null && node.getComSocket().isActive())
				.min(Comparator.comparing((ClusterNode node) -> !node.id().equals(primary))
						.thenComparing(ClusterNode::id)).map(ClusterNode::id).orElse(null);
		if (target == null) return CompletableFuture.completedFuture(null);

		// Target the same store for both scalar counts. No job records cross the network.
		return count(cache, target, QueueEntryStatus.NEW)
				.thenCompose(waiting -> count(cache, target, QueueEntryStatus.IN_PROCESS)
						.thenApply(running -> new Load(target, waiting, running)))
				.completeOnTimeout(null, REMOTE_LOAD_TIMEOUT_MS, MILLISECONDS)
				.exceptionally(failure -> null);
	}

	private static CompletableFuture<Long> count(Cache<?> cache, String target, QueueEntryStatus status) {
		var count = new CompletableFuture<Long>();
		cache.aggregate(Q.val("status").eq(status).end().count(), new AggregateOptions().setTargetNodeId(target), result -> {
			if (result.succeeded()) count.complete(result.result().getValue());
			else count.completeExceptionally(result.cause());
		});
		return count;
	}

	/**
	 * Per-member sample with the start time in Unix epoch milliseconds.
	 *
	 * @param nodeId the node identifier
	 * @param observedAt the observation time in epoch milliseconds
	 * @param queueCaches the settings for queue caches
	 * @param workers the queue workers included in the sample
	 */
	public record NodeSample(String nodeId, long observedAt, List<QueueCacheSample> queueCaches, List<WorkerSample> workers) {}

	/**
	 * Placement, actual local depth when stored, and configured bounds for a QueueCache.
	 *
	 * @param name the name of the resource
	 * @param mode the placement mode of the cache or queue
	 * @param localOnly whether the cache is restricted to the local node
	 * @param primaryNodeId the node identifier of the current primary
	 * @param primaryTerm the current primary leadership term
	 * @param storeNodeIds the identifiers of the nodes that store entries for the cache
	 * @param depth the number of records currently queued
	 * @param capacity the maximum number of entries the buffer can hold
	 * @param overflowPolicy the policy applied when the producer queue is full
	 */
	public record QueueCacheSample(String name, CacheMode mode, boolean localOnly, String primaryNodeId, long primaryTerm,
			List<String> storeNodeIds, Long depth, long capacity, QueueCapacityMode overflowPolicy) {}

	/**
	 * Active worker configuration and job measurements. Completion counters are process-local.
	 *
	 * @param instanceId the identifier of this running instance
	 * @param name the name of the resource
	 * @param backingCacheName the name of the cache that stores queued entries
	 * @param mode the placement mode of the cache or queue
	 * @param parallelism the number of jobs that may run in parallel
	 * @param pollIntervalMs the polling interval in milliseconds
	 * @param executionTimeoutMs the execution timeout in milliseconds
	 * @param load the measured load of the worker
	 * @param completed the number of completed operations
	 * @param failed whether the operation failed
	 */
	public record WorkerSample(String instanceId, String name, String backingCacheName, CacheMode mode, int parallelism,
			long pollIntervalMs, long executionTimeoutMs, Load load, long completed, long failed) {}

	/**
	 * Measured active workload at one source store.
	 *
	 * @param sourceNodeId the identifier of the source node
	 * @param waiting the number of operations waiting to start
	 * @param running the number of operations in progress
	 */
	public record Load(String sourceNodeId, long waiting, long running) {}
}
