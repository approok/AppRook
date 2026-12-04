package com.approok.cache;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

import com.approok.core.buffer.Buffer;
import com.approok.core.json.Json;
import com.approok.core.telemetry.InfrastructureHistoryConfig;
import com.approok.core.telemetry.ProducerHistorySource;
import com.approok.core.type.CacheMode;
import com.approok.core.worker.QueueWorkerHistorySource;
import com.fasterxml.jackson.annotation.JsonInclude;

/** Bounded cache registry observations. No cache entry or replication operation is visited. */
public final class InfrastructureHistorySampler implements AutoCloseable {
	/**
	 * Maximum encoded size of an infrastructure history response in bytes.
	 */
	public static final int MAX_REPORT_BYTES = 256 * 1024;
	private static final Settings DISABLED = new Settings(false, false, 0);
	private static final Pattern RESOURCE_NAME = Pattern.compile("[\\p{L}\\p{N}._ -]{1,128}");
	private static final RateSample NO_RATES = new RateSample(List.of(), false, List.of(), false);
	private static final QueueWorkerHistorySource.Batch NO_WORKERS = new QueueWorkerHistorySource.Batch(List.of(), false);
	private final InfrastructureHistoryConfig config;
	private final LongSupplier wallTime;
	private final QueueWorkerHistorySource workers;
	private final ProducerHistorySource producer;
	private final ArrayDeque<Sample> buffer = new ArrayDeque<>();
	private Map<Cache<?>, CacheActivity> activities = new IdentityHashMap<>();
	private ScheduledFuture<?> task;
	private boolean closed;
	private long sequence;

	private InfrastructureHistorySampler(InfrastructureHistoryConfig config, LongSupplier wallTime) {
		this.config = config;
		this.wallTime = wallTime;
		workers = config != null && config.queueWorkerHistoryEnabled()
				? new QueueWorkerHistorySource(config.sampleIntervalMs(), config.workerLimit()) : null;
		producer = config != null && config.producerHistoryEnabled() ? new ProducerHistorySource(config.sampleIntervalMs()) : null;
	}

	/**
	 * Starts observations on the supplied scheduler if either family is enabled.
	 * @param caching local cache registry
	 * @param config effective history policy, or null to leave collection disabled
	 * @param scheduler runtime-owned worker scheduler
	 * @return an owned sampler to close during runtime shutdown
	 */
	public static InfrastructureHistorySampler start(Caching caching, InfrastructureHistoryConfig config, ScheduledExecutorService scheduler) {
		return start(caching, config, scheduler, System::currentTimeMillis);
	}

	static InfrastructureHistorySampler start(Caching caching, InfrastructureHistoryConfig config, ScheduledExecutorService scheduler,
			LongSupplier wallTime) {
		var sampler = new InfrastructureHistorySampler(config, wallTime);
		if (config != null && config.enabled()) sampler.task = scheduler.scheduleWithFixedDelay(() -> {
			try { sampler.sample(caching); }
			catch (RuntimeException unavailable) {
				sampler.add(wallTime.getAsLong(), true, List.of(),
						new RateSample(List.of(), config.cacheRatesEnabled(), List.of(), config.queueRatesEnabled()),
						new QueueWorkerHistorySource.Batch(List.of(), config.queueWorkerHistoryEnabled()), null, config.producerHistoryEnabled());
			}
		}, 0, config.sampleIntervalMs(), TimeUnit.MILLISECONDS);
		return sampler;
	}

	private void sample(Caching caching) {
		long at = wallTime.getAsLong();
		var selected = new ArrayList<Resource>();
		var iterator = caching.getCaches().values().iterator();
		boolean collectStorage = config.queuesEnabled() || config.cachesEnabled();
		boolean partial = false;
		int examined = 0;
		while (collectStorage && iterator.hasNext()) {
			if (examined++ == config.maxResourcesPerNode() * 4 || selected.size() == config.maxResourcesPerNode()) {
				partial = true;
				break;
			}
			if (!(iterator.next() instanceof Cache<?> cache) || cache.getConfig() == null) continue;
			boolean queue = cache instanceof QueueCache<?>;
			if (queue ? !config.queuesEnabled() : !config.cachesEnabled()) continue;
			String name = cache.getName();
			if (!validName(name)) { partial = true; continue; }
			var mode = cache.getConfig().getCacheMode();
			boolean local = caching.getCluster() == null || mode == CacheMode.LOCAL;
			if (!local && !caching.isStoreNode(cache)) continue;
			long term = cache.getPrimaryTerm();
			String primary = cache.getPrimaryNodeId();
			boolean readyPrimary = !local && Objects.equals(primary, caching.getContext().id()) && cache.isPrimaryReady();
			// A queue's replica depth is never a substitute for the cluster queue.
			if (queue && !local && !readyPrimary) continue;
			var placement = local ? Placement.LOCAL : readyPrimary ? Placement.PRIMARY
					: primary == null || Objects.equals(primary, caching.getContext().id()) ? Placement.STORE
					: mode == CacheMode.PARTITIONED ? Placement.PARTITION : Placement.REPLICA;
			Long pending = !queue && readyPrimary ? cache.remoteQueueEntries().mappingCount() : null;
			long entries = cache.store().mappingCount();
			if (!local && (term != cache.getPrimaryTerm() || !Objects.equals(primary, cache.getPrimaryNodeId())
					|| readyPrimary != (Objects.equals(primary, caching.getContext().id()) && cache.isPrimaryReady()))) {
				partial = true;
				continue;
			}
			selected.add(new Resource(queue ? Kind.QUEUE : Kind.CACHE, name, mode, placement, entries, pending));
		}
		var rates = config.cacheRatesEnabled() || config.queueRatesEnabled() ? sampleRates(caching) : NO_RATES;
		var workerWindows = NO_WORKERS;
		if (workers != null) {
			try { workerWindows = workers.sample(caching.getContext().queueManager()); }
			catch (RuntimeException unavailable) { workerWindows = new QueueWorkerHistorySource.Batch(List.of(), true); }
		}
		ProducerHistorySource.Reading producerReading = null;
		boolean producerPartial = false;
		if (producer != null) {
			try { producerReading = producer.sample(caching.getContext()); }
			catch (RuntimeException unavailable) { producerPartial = true; }
		}
		add(at, partial, selected, rates, workerWindows, producerReading, producerPartial);
	}

	private synchronized RateSample sampleRates(Caching caching) {
		if (closed) return NO_RATES;
		var cacheRates = new ArrayList<CacheRate>();
		var queueRates = new ArrayList<QueueRate>();
		Map<Cache<?>, CacheActivity> next = new IdentityHashMap<>();
		var iterator = caching.getCaches().values().iterator();
		int examined = 0;
		boolean cachePartial = false;
		boolean queuePartial = false;
		long maxWindow = TimeUnit.MILLISECONDS.toNanos(2L * config.sampleIntervalMs());
		while (iterator.hasNext()) {
			if (examined++ == config.maxResourcesPerNode() * 4 || next.size() == config.maxResourcesPerNode()) {
				cachePartial |= config.cacheRatesEnabled();
				queuePartial |= config.queueRatesEnabled();
				break;
			}
			if (!(iterator.next() instanceof Cache<?> cache) || cache.getConfig() == null) continue;
			boolean queue = cache instanceof QueueCache<?>;
			if (queue ? !config.queueRatesEnabled() : !config.cacheRatesEnabled()) continue;
			var name = cache.getName();
			if (!validName(name)) {
				queuePartial |= queue;
				cachePartial |= !queue;
				continue;
			}
			var activity = activities.get(cache);
			long now = System.nanoTime();
			if (activity == null) {
				activity = new CacheActivity(now);
				setActivity(cache, activity);
			} else {
				var window = activity.sample(now);
				long measuredAt = wallTime.getAsLong();
				var mode = cache.getConfig().getCacheMode();
				if (window.nanos() <= 0 || window.nanos() > maxWindow) {
					queuePartial |= queue;
					cachePartial |= !queue;
				} else if (queue) {
					queueRates.add(new QueueRate(name, mode, measuredAt, window.nanos(), window.writes(), window.reads()));
				} else {
					cacheRates.add(new CacheRate(name, mode, measuredAt, window.nanos(), window.reads(), window.writes()));
				}
			}
			next.put(cache, activity);
		}
		activities.keySet().stream().filter(cache -> !next.containsKey(cache)).forEach(cache -> setActivity(cache, null));
		activities = next;
		return new RateSample(List.copyOf(cacheRates), cachePartial, List.copyOf(queueRates), queuePartial);
	}

	private static void setActivity(Cache<?> cache, CacheActivity activity) {
		if (cache instanceof QueueCache<?> queue) queue.observeQueueActivity(activity);
		else cache.observeActivity(activity);
	}

	private synchronized void add(long at, boolean partial, List<Resource> selected, RateSample rates, QueueWorkerHistorySource.Batch workers,
			ProducerHistorySource.Reading producer, boolean producerPartial) {
		if (closed) return;
		if (buffer.size() == config.storage().maxPendingSamples()) buffer.removeFirst();
		buffer.addLast(new Sample(++sequence, at, partial, List.copyOf(selected),
				rates.cacheRates(), rates.cachePartial(), rates.queueRates(), rates.queuePartial(), workers.windows(), workers.partial(),
				producer, producerPartial));
	}

	private synchronized Report snapshot(String nodeId, long after, int limit, boolean includeCacheRates, boolean includeQueueRates,
			boolean includeQueueWorkers, boolean includeProducer) {
		if (closed || config == null) return new Report(nodeId, DISABLED, 0, after, List.of(), false);
		boolean cacheRatesEnabled = includeCacheRates && config.cacheRatesEnabled();
		boolean queueRatesEnabled = includeQueueRates && config.queueRatesEnabled();
		boolean queueWorkersEnabled = includeQueueWorkers && config.queueWorkerHistoryEnabled();
		boolean producerHistoryEnabled = includeProducer && config.producerHistoryEnabled();
		if (!config.queuesEnabled() && !config.cachesEnabled() && !cacheRatesEnabled && !queueRatesEnabled && !queueWorkersEnabled && !producerHistoryEnabled)
			return new Report(nodeId, DISABLED, 0, after, List.of(), false);
		var settings = new Settings(config.queuesEnabled(), config.cachesEnabled(), config.sampleIntervalMs(), cacheRatesEnabled, queueRatesEnabled,
				queueWorkersEnabled, producerHistoryEnabled);
		long first = buffer.isEmpty() ? 0 : buffer.getFirst().sequence();
		var samples = buffer.stream().filter(sample -> sample.sequence() > after).limit(limit)
				.map(sample -> sample.selected(cacheRatesEnabled, queueRatesEnabled, queueWorkersEnabled, producerHistoryEnabled)).toList();
		long cursor = samples.isEmpty() ? after : samples.getLast().sequence();
		return new Report(nodeId, settings, first, cursor, samples, cursor < sequence);
	}

	/**
	 * Encodes the largest available page within the transport limit. The caller owns the returned buffer.
	 * @param nodeId runtime serving the request
	 * @param after last acknowledged sequence
	 * @param limit remaining sample allowance for the current poll
	 * @return the page ending at the last sequence actually included
	 */
	public Buffer page(String nodeId, long after, int limit) {
		return page(nodeId, after, limit, false);
	}

	/**
	 * Encodes one page with cache-rate samples when the collector requested the optional wire fields.
	 * @param nodeId runtime serving the request
	 * @param after last acknowledged sequence
	 * @param limit remaining sample allowance for the current poll
	 * @param includeCacheRates whether the collector understands cache-rate observations
	 * @return caller-owned buffer ending at the last included sequence
	 */
	public Buffer page(String nodeId, long after, int limit, boolean includeCacheRates) {
		return page(nodeId, after, limit, includeCacheRates, false);
	}

	/**
	 * Encodes a page for the collector with independently negotiated rate families.
	 * @param nodeId runtime serving the request
	 * @param after last acknowledged sequence
	 * @param limit remaining sample allowance for the current poll
	 * @param includeCacheRates whether the collector accepts cache operations
	 * @param includeQueueRates whether the collector accepts queue operations
	 * @return caller-owned buffer ending at the last included sequence
	 */
	public Buffer page(String nodeId, long after, int limit, boolean includeCacheRates, boolean includeQueueRates) {
		return page(nodeId, after, limit, includeCacheRates, includeQueueRates, false);
	}

	/**
	 * Returns a caller-owned page containing the negotiated operation and worker observations.
	 *
	 * @param nodeId the node identifier
	 * @param after the last sequence already read, exclusive
	 * @param limit the maximum number of entries to include
	 * @param includeCacheRates whether to include cache rate samples
	 * @param includeQueueRates whether to include queue rate samples
	 * @param includeQueueWorkers whether to include queue worker samples
	 * @return the encoded history page
	 */
	public Buffer page(String nodeId, long after, int limit, boolean includeCacheRates, boolean includeQueueRates, boolean includeQueueWorkers) {
		return page(nodeId, after, limit, includeCacheRates, includeQueueRates, includeQueueWorkers, false);
	}

	/**
	 * Returns a caller-owned page containing the negotiated infrastructure histories.
	 *
	 * @param nodeId the node identifier
	 * @param after the last sequence already read, exclusive
	 * @param limit the maximum number of entries to include
	 * @param includeCacheRates whether to include cache rate samples
	 * @param includeQueueRates whether to include queue rate samples
	 * @param includeQueueWorkers whether to include queue worker samples
	 * @param includeProducer whether to include producer samples
	 * @return the encoded history page
	 */
	public Buffer page(String nodeId, long after, int limit, boolean includeCacheRates, boolean includeQueueRates, boolean includeQueueWorkers,
			boolean includeProducer) {
		if (after < 0 || limit < 1 || limit > InfrastructureHistoryConfig.MAX_REPORT_SAMPLES)
			throw new IllegalArgumentException("Invalid infrastructure history page request");
		var report = snapshot(nodeId, after, limit, includeCacheRates, includeQueueRates, includeQueueWorkers, includeProducer);
		var encoded = Json.encodeToBuffer(report);
		if (encoded.length() <= MAX_REPORT_BYTES) return encoded;
		encoded.release();
		int first = 1, last = report.samples().size() - 1;
		int fit = 0;
		while (first <= last) {
			int count = (first + last) / 2;
			encoded = Json.encodeToBuffer(prefix(report, count));
			int bytes = encoded.length();
			encoded.release();
			if (bytes <= MAX_REPORT_BYTES) {
				fit = count;
				first = count + 1;
			} else {
				last = count - 1;
			}
		}
		if (fit == 0) throw new IllegalStateException("Infrastructure history sample exceeds its transport limit");
		return Json.encodeToBuffer(prefix(report, fit));
	}

	private static Report prefix(Report report, int count) {
		var samples = report.samples().subList(0, count);
		return new Report(report.nodeId(), report.settings(), report.firstSequence(), samples.getLast().sequence(), samples, true);
	}

	/** Cancels future sampling and releases the buffered observations. */
	@Override public synchronized void close() {
		closed = true;
		if (task != null) task.cancel(false);
		if (workers != null) workers.close();
		if (producer != null) producer.close();
		activities.keySet().forEach(cache -> setActivity(cache, null));
		activities.clear();
		buffer.clear();
	}

	/**
	 * Checks whether a cache or queue name can be included in infrastructure history.
	 *
	 * @param name the candidate resource name
	 * @return whether the name is eligible
	 */
	public static boolean validName(String name) { return name != null && RESOURCE_NAME.matcher(name).matches(); }
	/**
	 * Builds the cluster topic used to fetch infrastructure history for one node.
	 *
	 * @param nodeId the node identifier
	 * @return the node's infrastructure history topic
	 */
	public static String topic(String nodeId) { return nodeId + "-infrastructure-history"; }
	/**
	 * Identifies the source of an infrastructure reading.
	 */
	public enum Kind {
		/**
		 * A queue cache.
		 */
		QUEUE,
		/**
		 * An ordinary cache.
		 */
		CACHE,
		/**
		 * The telemetry producer.
		 */
		PRODUCER
	}
	/**
	 * Describes the node's role for a sampled infrastructure resource.
	 */
	public enum Placement {
		/**
		 * Storage local to this node.
		 */
		LOCAL,
		/**
		 * The primary for replicated storage.
		 */
		PRIMARY,
		/**
		 * A replica of the primary's data.
		 */
		REPLICA,
		/**
		 * A store for a partition.
		 */
		PARTITION,
		/**
		 * A store node without a more specific role.
		 */
		STORE,
		/**
		 * The node where the measured cache or queue operation originated, regardless of where the data is stored.
		 */
		CALLER,
		/**
		 * A node running a queue worker.
		 */
		WORKER,
		/**
		 * A node with producer readings.
		 */
		PRODUCER
	}
	/**
	 * Shows which infrastructure histories are available and how often the node samples them.
	 *
	 * @param queuesEnabled whether queue readings are collected
	 * @param cachesEnabled whether cache readings are collected
	 * @param sampleIntervalMs the sampling interval in milliseconds
	 * @param cacheRatesEnabled whether cache operation rates are collected
	 * @param queueRatesEnabled whether queue operation rates are collected
	 * @param queueWorkerHistoryEnabled whether queue worker activity is collected
	 * @param producerHistoryEnabled whether telemetry producer history is collected
	 */
	public record Settings(boolean queuesEnabled, boolean cachesEnabled, int sampleIntervalMs,
			@JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean cacheRatesEnabled,
			@JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean queueRatesEnabled,
			@JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean queueWorkerHistoryEnabled,
			@JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean producerHistoryEnabled) {
		/**
		 * Describes queue and cache sampling without rates, worker history, or producer history.
		 *
		 * @param queuesEnabled whether queue readings are collected
		 * @param cachesEnabled whether cache readings are collected
		 * @param sampleIntervalMs the sampling interval in milliseconds
		 */
		public Settings(boolean queuesEnabled, boolean cachesEnabled, int sampleIntervalMs) {
			this(queuesEnabled, cachesEnabled, sampleIntervalMs, false, false, false);
		}
		/**
		 * Describes queue and cache sampling with optional cache rates.
		 *
		 * @param queuesEnabled whether queue readings are collected
		 * @param cachesEnabled whether cache readings are collected
		 * @param sampleIntervalMs the sampling interval in milliseconds
		 * @param cacheRatesEnabled whether cache operation rates are collected
		 */
		public Settings(boolean queuesEnabled, boolean cachesEnabled, int sampleIntervalMs, boolean cacheRatesEnabled) {
			this(queuesEnabled, cachesEnabled, sampleIntervalMs, cacheRatesEnabled, false, false);
		}
		/**
		 * Describes queue and cache sampling and optional rates for both.
		 *
		 * @param queuesEnabled whether queue readings are collected
		 * @param cachesEnabled whether cache readings are collected
		 * @param sampleIntervalMs the sampling interval in milliseconds
		 * @param cacheRatesEnabled whether cache operation rates are collected
		 * @param queueRatesEnabled whether queue operation rates are collected
		 */
		public Settings(boolean queuesEnabled, boolean cachesEnabled, int sampleIntervalMs, boolean cacheRatesEnabled, boolean queueRatesEnabled) {
			this(queuesEnabled, cachesEnabled, sampleIntervalMs, cacheRatesEnabled, queueRatesEnabled, false);
		}
		/**
		 * Describes queue and cache sampling, rates, and worker history.
		 *
		 * @param queuesEnabled whether queue readings are collected
		 * @param cachesEnabled whether cache readings are collected
		 * @param sampleIntervalMs the sampling interval in milliseconds
		 * @param cacheRatesEnabled whether cache operation rates are collected
		 * @param queueRatesEnabled whether queue operation rates are collected
		 * @param queueWorkerHistoryEnabled whether queue worker activity is collected
		 */
		public Settings(boolean queuesEnabled, boolean cachesEnabled, int sampleIntervalMs, boolean cacheRatesEnabled, boolean queueRatesEnabled,
				boolean queueWorkerHistoryEnabled) {
			this(queuesEnabled, cachesEnabled, sampleIntervalMs, cacheRatesEnabled, queueRatesEnabled, queueWorkerHistoryEnabled, false);
		}
	}
	/**
	 * Reports the size, placement, and available replication backlog of a cache or queue.
	 *
	 * @param kind the category of resource or operation
	 * @param name the name of the resource
	 * @param mode the placement mode of the cache or queue
	 * @param placement the node's storage or processing role for this resource
	 * @param entries the number of entries held by the resource
	 * @param pendingReplication the replication backlog, or {@code null} when unavailable
	 */
	public record Resource(Kind kind, String name, CacheMode mode, Placement placement, long entries, Long pendingReplication) {}
	/**
	 * Reports cache reads and writes counted during one observed interval.
	 *
	 * @param name the name of the resource
	 * @param mode the placement mode of the cache or queue
	 * @param measuredAt the sample time in epoch milliseconds
	 * @param observedNanos the duration of the observation window in nanoseconds
	 * @param reads the number of cache reads during the observation window
	 * @param writes the number of cache writes during the observation window
	 */
	public record CacheRate(String name, CacheMode mode, long measuredAt, long observedNanos, long reads, long writes) {}
	/**
	 * Reports enqueue and dequeue activity during one observed interval.
	 *
	 * @param name the name of the resource
	 * @param mode the placement mode of the cache or queue
	 * @param measuredAt the sample time in epoch milliseconds
	 * @param observedNanos the duration of the observation window in nanoseconds
	 * @param enqueued the number of entries enqueued during this interval
	 * @param dequeued the number of entries dequeued during this interval
	 */
	public record QueueRate(String name, CacheMode mode, long measuredAt, long observedNanos, long enqueued, long dequeued) {}
	/**
	 * Carries the rate samples collected from one source along with its completeness status.
	 */
	private record RateSample(List<CacheRate> cacheRates, boolean cachePartial, List<QueueRate> queueRates, boolean queuePartial) {}
	/**
	 * Combines the infrastructure readings captured during one sampling pass.
	 *
	 * @param sequence the sequence assigned to the sample
	 * @param measuredAt the sample time in epoch milliseconds
	 * @param partial whether the reading is incomplete
	 * @param resources the resource size readings from this pass
	 * @param cacheRates the cache activity readings in this sample
	 * @param cacheRatesPartial whether some cache activity readings are missing
	 * @param queueRates the queue activity readings in this sample
	 * @param queueRatesPartial whether some queue activity readings are missing
	 * @param workerWindows the queue worker activity readings in this sample
	 * @param workersPartial whether some queue worker activity readings are missing
	 * @param producer the producer reading, or {@code null} when it was not included
	 * @param producerPartial whether the producer reading is incomplete
	 */
	public record Sample(long sequence, long measuredAt, boolean partial, List<Resource> resources,
			@JsonInclude(JsonInclude.Include.NON_EMPTY) List<CacheRate> cacheRates,
			@JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean cacheRatesPartial,
			@JsonInclude(JsonInclude.Include.NON_EMPTY) List<QueueRate> queueRates,
			@JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean queueRatesPartial,
			@JsonInclude(JsonInclude.Include.NON_EMPTY) List<QueueWorkerHistorySource.Window> workerWindows,
			@JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean workersPartial,
			@JsonInclude(JsonInclude.Include.NON_NULL) ProducerHistorySource.Reading producer,
			@JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean producerPartial) {
		/**
		 * Combines the supplied readings and treats missing rate or worker lists as empty.
		 *
		 * @param sequence the sequence assigned to the sample
		 * @param measuredAt the sample time in epoch milliseconds
		 * @param partial whether the reading is incomplete
		 * @param resources the resource size readings from this pass
		 * @param cacheRates the cache activity readings in this sample
		 * @param cacheRatesPartial whether some cache activity readings are missing
		 * @param queueRates the queue activity readings in this sample
		 * @param queueRatesPartial whether some queue activity readings are missing
		 * @param workerWindows the queue worker activity readings in this sample
		 * @param workersPartial whether some queue worker activity readings are missing
		 * @param producer the producer reading, or {@code null} when it was not included
		 * @param producerPartial whether the producer reading is incomplete
		 */
		public Sample {
			if (cacheRates == null) cacheRates = List.of();
			if (queueRates == null) queueRates = List.of();
			if (workerWindows == null) workerWindows = List.of();
		}

		/**
		 * Creates a sample with resource sizes and no activity measurements.
		 *
		 * @param sequence the sequence assigned to the sample
		 * @param measuredAt the sample time in epoch milliseconds
		 * @param partial whether the reading is incomplete
		 * @param resources the resource size readings from this pass
		 */
		public Sample(long sequence, long measuredAt, boolean partial, List<Resource> resources) {
			this(sequence, measuredAt, partial, resources, List.of(), false, List.of(), false, List.of(), false);
		}
		/**
		 * Creates a sample with resource sizes and cache activity.
		 *
		 * @param sequence the sequence assigned to the sample
		 * @param measuredAt the sample time in epoch milliseconds
		 * @param partial whether the reading is incomplete
		 * @param resources the resource size readings from this pass
		 * @param cacheRates the cache activity readings in this sample
		 * @param cacheRatesPartial whether some cache activity readings are missing
		 */
		public Sample(long sequence, long measuredAt, boolean partial, List<Resource> resources,
				List<CacheRate> cacheRates, boolean cacheRatesPartial) {
			this(sequence, measuredAt, partial, resources, cacheRates, cacheRatesPartial, List.of(), false, List.of(), false);
		}
		/**
		 * Creates a sample with resource sizes, cache activity, and queue activity.
		 *
		 * @param sequence the sequence assigned to the sample
		 * @param measuredAt the sample time in epoch milliseconds
		 * @param partial whether the reading is incomplete
		 * @param resources the resource size readings from this pass
		 * @param cacheRates the cache activity readings in this sample
		 * @param cacheRatesPartial whether some cache activity readings are missing
		 * @param queueRates the queue activity readings in this sample
		 * @param queueRatesPartial whether some queue activity readings are missing
		 */
		public Sample(long sequence, long measuredAt, boolean partial, List<Resource> resources,
				List<CacheRate> cacheRates, boolean cacheRatesPartial, List<QueueRate> queueRates, boolean queueRatesPartial) {
			this(sequence, measuredAt, partial, resources, cacheRates, cacheRatesPartial, queueRates, queueRatesPartial, List.of(), false);
		}
		/**
		 * Creates a sample with resource sizes, rates, and worker activity.
		 *
		 * @param sequence the sequence assigned to the sample
		 * @param measuredAt the sample time in epoch milliseconds
		 * @param partial whether the reading is incomplete
		 * @param resources the resource size readings from this pass
		 * @param cacheRates the cache activity readings in this sample
		 * @param cacheRatesPartial whether some cache activity readings are missing
		 * @param queueRates the queue activity readings in this sample
		 * @param queueRatesPartial whether some queue activity readings are missing
		 * @param workerWindows the queue worker activity readings in this sample
		 * @param workersPartial whether some queue worker activity readings are missing
		 */
		public Sample(long sequence, long measuredAt, boolean partial, List<Resource> resources, List<CacheRate> cacheRates,
				boolean cacheRatesPartial, List<QueueRate> queueRates, boolean queueRatesPartial,
				List<QueueWorkerHistorySource.Window> workerWindows, boolean workersPartial) {
			this(sequence, measuredAt, partial, resources, cacheRates, cacheRatesPartial, queueRates, queueRatesPartial,
					workerWindows, workersPartial, null, false);
		}

		Sample selected(boolean cache, boolean queue, boolean workers, boolean includeProducer) {
			if (cache && queue && workers && includeProducer) return this;
			return new Sample(sequence, measuredAt, partial, resources,
					cache ? cacheRates : List.of(), cache && cacheRatesPartial,
					queue ? queueRates : List.of(), queue && queueRatesPartial,
					workers ? workerWindows : List.of(), workers && workersPartial, includeProducer ? producer : null,
					includeProducer && producerPartial);
		}
	}
	/**
	 * A page of samples from a node. Continue with its cursor when more retained samples are
	 * available.
	 *
	 * @param nodeId the node identifier
	 * @param settings the settings used to produce this report
	 * @param firstSequence the oldest retained sequence, or zero if no samples are retained
	 * @param cursor the sequence to pass as the next page's cursor
	 * @param samples the readings returned in this page
	 * @param hasMore whether the node has more results after this page's cursor
	 */
	public record Report(String nodeId, Settings settings, long firstSequence, long cursor, List<Sample> samples, boolean hasMore) {}
}
