package com.approok.core.worker;

import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import com.approok.cache.Cache;
import com.approok.cache.CacheConfig;
import com.approok.cache.query.eval.ResultEntry;
import com.approok.core.Context;
import com.approok.core.async.Handler;
import com.approok.core.documentation.ChannelDocument;
import com.approok.core.threading.AppRookRunnable;
import com.approok.core.threading.AppRookThreadFactory;
import com.approok.core.type.CacheMode;
import com.approok.core.type.QueueEntryStatus;

import io.netty.channel.nio.NioEventLoopGroup;

/**
 * Dispatches cache-backed queue entries up to a configured concurrency limit.
 * Register the operation with an execution handler. Finish, fail, or release
 * each entry after processing so the worker can accept another entry. When
 * enabled, metrics are published under an address derived from the worker name.
 *
 * @param <T> the queue entry type
 * @author Muharrem Ugurelli
 */
public class QueueWorker<T extends AbstractQueueEntry> {

	/** Creates an unconfigured queue worker. */
	public QueueWorker() {
	}

	/**
	 * Default queue worker execution timeout in milliseconds
	 * <p>
	 * Default = 0 -> timeout disabled
	 */
	private final long DEFAULT_QUEUE_WORKER_TIME_OUT = 0;

	private Context context;
	private String name;
	private NioEventLoopGroup workerEventLoopGroup;

	private int parallelProcessCount;
	private long period;
	private long initialDelay;
	private long metricCollectionFrequency = 1000;
	private QueueWorkerCache<T> queueCache;
	private CacheConfig<T> cacheConfiguration;

	private Handler<QueueWorkerExecution<T>> onExecute;

	private String cacheName;
	private QueueWorkerMetrics<T> metrics;
	private Handler<T> onTimeOut;
	private long timeOut = DEFAULT_QUEUE_WORKER_TIME_OUT;
	private boolean disposed;
	private final String instanceId = UUID.randomUUID().toString();
	private volatile QueueWorkerHistorySource.Activity history;
	private final Map<String, ChannelDocument> documents = new ConcurrentHashMap<>();

	/**
	 * Attaches the contract for a named job type processed by this worker.
	 *
	 * @param jobType the queue job type
	 * @param document the documentation attached to the route or handler
	 * @return this queue worker
	 */
	public QueueWorker<T> document(String jobType, ChannelDocument document) {
		if (Objects.requireNonNull(jobType, "jobType").isBlank()) {
			throw new IllegalArgumentException("Queue job type must not be blank");
		}
		documents.put(jobType, Objects.requireNonNull(document, "document"));
		return this;
	}

	/** {@return an immutable snapshot of this worker's documented job types} */
	public Map<String, ChannelDocument> documents() {
		return Map.copyOf(documents);
	}

	String instanceId() {
		return instanceId;
	}

	void observeHistory(QueueWorkerHistorySource.Activity activity) { history = activity; }

	private void registerForInspection() {
		if (getContext() != null) {
			getContext().queueManager().register(this);
		}
	}

	/**
	 * Creates a queue worker from the supplied input.
	 *
	 * @param <T> type of the value handled by this API
	 * @param context context for this operation
	 * @param name name
	 * @param cache cache for this operation
	 * @param parallelProcessCount parallel process count for this operation
	 * @param period interval in milliseconds between executions
	 * @param initialDelay delay before first execution in milliseconds
	 * @param enableMetric whether enable metric is enabled
	 * @return the resulting queue worker
	 */
	public static <T extends AbstractQueueEntry> QueueWorker<T> create(Context context, String name,
			QueueWorkerCache<T> cache, int parallelProcessCount, long period, long initialDelay, boolean enableMetric) {

		try {
			QueueWorker<T> queueWorker = new QueueWorker<T>();
			queueWorker.setName(name);
			queueWorker.setContext(context);
			queueWorker.setQueueCache(cache);
			queueWorker.setWorkerEventLoopGroup(new NioEventLoopGroup(parallelProcessCount, new AppRookThreadFactory()));
			queueWorker.setParallelProcessCount(parallelProcessCount);
			queueWorker.setPeriod(period);
			queueWorker.setInitialDelay(initialDelay);
			queueWorker.initConsumers();

			if (enableMetric) {
				queueWorker.setMetrics(new QueueWorkerMetrics<T>(cache, 100));
			}

			if (cache.getCache() != null) {
				queueWorker.registerForInspection();
			}
			return queueWorker;
		} catch (Exception e) {
			e.printStackTrace();
			return null;
		}

	}

	/**
	 * Creates a queue worker from the supplied input.
	 *
	 * @param <T> type of the value handled by this API
	 * @param context context for this operation
	 * @param name name
	 * @param parallelProcessCount parallel process count for this operation
	 * @param period interval in milliseconds between executions
	 * @param initialDelay delay before first execution in milliseconds
	 * @param enableMetric whether enable metric is enabled
	 * @return the resulting queue worker
	 */
	public static <T extends AbstractQueueEntry> QueueWorker<T> create(Context context, String name,
			int parallelProcessCount, long period, long initialDelay, boolean enableMetric) {

		CacheConfig<T> cacheConfig = new CacheConfig<T>(name + QueueManager.QUEUE_CACHE_SUFFUX)
				.setCacheMode(CacheMode.REPLICATED); 

		return QueueWorker.create(context, name, cacheConfig, parallelProcessCount, period, initialDelay, enableMetric);

	}

	/**
	 * Creates a queue worker from the supplied input.
	 *
	 * @param <T> type of the value handled by this API
	 * @param context context for this operation
	 * @param name name
	 * @param cacheConfiguration cache configuration for this operation
	 * @param parallelProcessCount parallel process count for this operation
	 * @param period interval in milliseconds between executions
	 * @param initialDelay delay before first execution in milliseconds
	 * @param enableMetric whether enable metric is enabled
	 * @return the resulting queue worker
	 */
	public static <T extends AbstractQueueEntry> QueueWorker<T> create(Context context, String name,
			CacheConfig<T> cacheConfiguration, int parallelProcessCount, long period, long initialDelay,
			boolean enableMetric) {

		return QueueWorker.create(context, name, new QueueWorkerCache<T>(context, cacheConfiguration),
				parallelProcessCount, period, initialDelay, enableMetric);

	}

	/**
	 * Initializes the backing queue if needed and prepares metrics before giving the configured worker to the callback.
	 *
	 * @param buildHandler callback that receives the worker after setup
	 */
	public void build(Handler<QueueWorker<T>> buildHandler) {
		if (getQueueCache().getCache() == null) {
			getQueueCache().init(hndlr -> {
				setCacheName(hndlr.getCache().getName());
				setQueueCache(hndlr);

				if (getMetrics() != null) {
					getMetrics().init();
				}
				registerForInspection();
				buildHandler.handle(this);
			});
		}
	}

	private void initConsumers() {

		if (getMetrics() != null) {
			getContext().eventBus().consumer(name + QueueManager.QUEUE_CACHE_METRIC_SUFFUX, handler -> {
				handler.replySuccess(getMetrics().toJson().toBuffer());
			});
		}

		getContext().eventBus().consumer(name + QueueManager.QUEUE_CONSUMER_ADD_ENTRY_SUFFUX, handler -> {
			try {

				addQueueEntry(handler.getBodyAsObject());
				handler.replySuccess(getSize());
			} catch (Exception e) {
				handler.replyFail(e);
			}
		});

		getContext().eventBus().consumer(name + QueueManager.QUEUE_CONSUMER_CLEAR_SUFFUX, handler -> {
			try {
				queueCache.removeAll();
				handler.replySuccess(getSize());
			} catch (Exception e) {
				handler.replyFail(e);
			}
		});

	}

	/**
	 * Starts periodic polling on the worker event loop group. Each tick can take work from the queue when the worker is idle.
	 */
	public void exucute() {
		var telemetry = context == null ? null : context.getAppRookConfig().getTelemetryConfig();
		boolean observeExecutions = telemetry != null && telemetry.infrastructureHistory() != null
				&& telemetry.infrastructureHistory().queueWorkerHistoryEnabled();
		getWorkerEventLoopGroup().scheduleAtFixedRate(new Runnable() {
			@Override
			public void run() {

				if (!isBusy()) {

					getQueueCache().takeNewest(parallelProcessCount).onComplete(hndlrGet -> {
						if (hndlrGet.succeeded()) {
							List<ResultEntry<T>> entries = hndlrGet.result();
							if (entries != null) {

								for (int i = 0; i < entries.size(); i++) {
									ResultEntry<T> entry = entries.get(i);
									getQueueCache().setEntryStatus(entry.getValue(), QueueEntryStatus.IN_PROCESS);
									getWorkerEventLoopGroup().execute(new AppRookRunnable<>(entry) {
										@Override
										public void run() {
											var execution = QueueWorkerExecution.create(getData().getValue(), getQueueCache());
											if (observeExecutions) execution.observe(() -> history);
											try {
												getOnExecute().handle(execution);
											} catch (RuntimeException | Error failure) {
												execution.observeOutcome(true);
												throw failure;
											}
										}
									});

								}
							} else {
								System.out.println("The worker is busy...");
							}
						} else {
							hndlrGet.cause().printStackTrace();
						}
					});

				}

				if (timeOut != 0) {
					for (Entry<Object, T> entry : getQueueCache().getAll(QueueEntryStatus.IN_PROCESS)) {
						if (System.currentTimeMillis() - entry.getValue().getTime() > getTimeOut()) {
							if (onTimeOut != null) {
								onTimeOut().handle(entry.getValue());

							}
						}
					}
				}

			}
		}, getInitialDelay(), getPeriod(), TimeUnit.MILLISECONDS);

		registerForInspection();
	}

	/**
	 * Clear all queue entries in the queue
	 * <p>
	 * The {@link #queueCache} will be cleared
	 */
	public void clear() {
		getQueueCache().removeAll();
	}

	/**
	 * Dispose the worker
	 * <p>
	 * Worker cache is automatically destroyed
	 */
	public void dispose() {
		setCacheConfiguration(null);
		getQueueCache().getCache().dispose();
		getContext().eventBus().removeConsumer(name + QueueManager.QUEUE_CACHE_METRIC_SUFFUX);
		getContext().eventBus().removeConsumer(name + QueueManager.QUEUE_CONSUMER_ADD_ENTRY_SUFFUX);
		getContext().eventBus().removeConsumer(name + QueueManager.QUEUE_CONSUMER_REMOVE_ENTRY_SUFFUX);
		getContext().eventBus().removeConsumer(name + QueueManager.QUEUE_CONSUMER_CLEAR_SUFFUX);
		getWorkerEventLoopGroup().shutdownGracefully();
		this.disposed = true;
		getContext().queueManager().unregister(this);

	}

	/**
	 * Shortcut method for shutdownGracefully(long, long, TimeUnit) with sensible
	 * default values.
	 */
	public void shutdownGracefully() {
		getWorkerEventLoopGroup().shutdownGracefully();
	}

	/**
	 * Signals this executor that the caller wants the executor to be shut down.
	 * Once this method is called, isShuttingDown() starts to return true, and the
	 * executor prepares to shut itself down.Unlike shutdown(), graceful shutdown
	 * ensures that no tasks are submitted for 'the quiet period'(usually a couple
	 * seconds) before it shuts itself down. If a task is submitted during the quiet
	 * period,it is guaranteed to be accepted and the quiet period will start over.
	 *
	 * @param quietPeriod quiet period for this operation
	 * @param timeout timeout in milliseconds
	 * @param unit unit for this operation
	 */
	public void shutdownGracefully(long quietPeriod, long timeout, TimeUnit unit) {
		getWorkerEventLoopGroup().shutdownGracefully(quietPeriod, timeout, unit);
	}

	/**
	 * Add an Entry to the queue
	 * <p>
	 * Entry order will be automatically set
	 *
	 * @param queueEntry queue entry for this operation
	 */
	public void addQueueEntry(T queueEntry) {
		getQueueCache().put(queueEntry);
	}

	/**
	 * Same as {@link #addQueueEntry(AbstractQueueEntry)} but with custom entry
	 * order
	 *
	 * @param queueEntry queue entry for this operation
	 * @param order order for this operation
	 */
	public void addQueueEntry(T queueEntry, long order) {
		getQueueCache().put(queueEntry);
	}

	/**
	 * Get number of entries in the queue
	 *
	 * @return the size
	 */
	public long getSize() {
		return getQueueCache().getCache().getSize();

	}

	/**
	 * Get number of entries in the queue with the given status
	 *
	 * @param entryStatus entry status for this operation
	 * @return the size
	 */
	public long getSize(QueueEntryStatus entryStatus) {
		if (entryStatus == null) {
			return getQueueCache().getCache().getSize(); 
		} else {
			return getQueueCache().getCache().localQuery((k, v) -> v.getStatus().equals(entryStatus)).size();
		}

	}

	/**
	 * {@link QueueWorker} is busy
	 *
	 * @return whether busy is set
	 */
	public boolean isBusy() {
		var cache = getQueueCache().getCache();
		var observed = history;
		if (observed == null) {
			return cache.localQuery((key, value) -> value.getStatus().equals(QueueEntryStatus.IN_PROCESS)).size() >= getParallelProcessCount();
		}
		long term = cache.getPrimaryTerm();
		boolean ownsLoad = loadIsAuthoritative(cache);
		long[] waiting = {0};
		int running = cache.localQuery((key, value) -> {
			var status = value.getStatus();
			if (status == QueueEntryStatus.NEW) waiting[0]++;
			return status.equals(QueueEntryStatus.IN_PROCESS);
		}).size();
		if (ownsLoad && term == cache.getPrimaryTerm() && loadIsAuthoritative(cache)) observed.load(waiting[0], running, term);
		else observed.unknownLoad();
		return running >= getParallelProcessCount();
	}

	boolean loadIsAuthoritative(Cache<?> cache) {
		return context.caching().isStoreNode(cache)
				&& (cache.getCluster() == null || cache.getConfig().getCacheMode() == CacheMode.LOCAL
						|| Objects.equals(cache.getPrimaryNodeId(), context.id()) && cache.isPrimaryReady());
	}

	/**
	 * {@link QueueWorker} is empty
	 *
	 * @return whether this queue worker is empty
	 */
	public boolean isEmpty() {
		return getQueueCache().getSize(QueueEntryStatus.IN_PROCESS) == 0
				&& getQueueCache().getSize(QueueEntryStatus.NEW) == 0;
	}

	/** {@return the event loop group for worker tasks} */
	public NioEventLoopGroup getWorkerEventLoopGroup() {
		return workerEventLoopGroup;
	}

	/**
	 * Sets the event loop group for worker tasks.
	 *
	 * @param workerEventLoopGroup new event loop group for worker tasks
	 */
	public void setWorkerEventLoopGroup(NioEventLoopGroup workerEventLoopGroup) {
		this.workerEventLoopGroup = workerEventLoopGroup;
	}

	/**
	 * Get the maximum parallel process count on worker
	 *
	 * @return the parallel process count
	 */
	public int getParallelProcessCount() {
		return parallelProcessCount;
	}

	/**
	 * Set the maximum parallel process count on worker
	 *
	 * @param parallelProcessCount new parallel process count
	 */
	public void setParallelProcessCount(int parallelProcessCount) {
		this.parallelProcessCount = parallelProcessCount;
	}

	/**
	 * Get run new process period
	 * <p>
	 * If a new entry exists in the
	 * QueueCache, The worker will run a new thread for the entry when event loop
	 * group is available
	 *
	 * @return the period
	 */
	public long getPeriod() {
		return period;
	}

	/**
	 * Set run new process period
	 * <p>
	 * If a new entry exists in the
	 * QueueCache, The worker will run a new thread for the entry when event loop
	 * group is available
	 *
	 * @param period new period
	 */
	public void setPeriod(long period) {
		this.period = period;
	}

	/**
	 * Get Initial Delay of starting the worker
	 *
	 * @return the delay before first execution in milliseconds
	 */
	public long getInitialDelay() {
		return initialDelay;
	}

	/**
	 * Set Initial Delay of starting the worker
	 *
	 * @param initialDelay new delay before first execution in milliseconds
	 */
	public void setInitialDelay(long initialDelay) {
		this.initialDelay = initialDelay;
	}

	/** {@return the queue cache} */
	public QueueWorkerCache<T> getQueueCache() {
		return queueCache;
	}

	/**
	 * Sets the queue cache.
	 *
	 * @param queueCache new queue cache
	 */
	public void setQueueCache(QueueWorkerCache<T> queueCache) {
		this.queueCache = queueCache;
	}

	/** {@return the on execute} */
	public Handler<QueueWorkerExecution<T>> getOnExecute() {
		return onExecute;
	}

	/**
	 * Sets the on execute.
	 *
	 * @param onExecute callback for the on execute event
	 */
	public void setOnExecute(Handler<QueueWorkerExecution<T>> onExecute) {
		this.onExecute = onExecute;
	}

	/** {@return the context} */
	public Context getContext() {
		return context;
	}

	/**
	 * Sets the context.
	 *
	 * @param context new context
	 */
	public void setContext(Context context) {
		this.context = context;
	}

	/** {@return the registered cache name} */
	public String getCacheName() {
		return cacheName;
	}

	/**
	 * Sets the registered cache name.
	 *
	 * @param cacheName registered cache name
	 */
	public void setCacheName(String cacheName) {
		this.cacheName = cacheName;
	}

	/** {@return the cache configuration} */
	public CacheConfig< T> getCacheConfiguration() {
		return cacheConfiguration;
	}

	/**
	 * Sets the cache configuration.
	 *
	 * @param cacheConfiguration new cache configuration
	 */
	public void setCacheConfiguration(CacheConfig< T> cacheConfiguration) {
		this.cacheConfiguration = cacheConfiguration;
	}

	/** {@return the metric collection frequency} */
	public long getMetricCollectionFrequency() {
		return metricCollectionFrequency;
	}

	/**
	 * Sets the metric collection frequency.
	 *
	 * @param metricCollectionFrequency new metric collection frequency
	 */
	public void setMetricCollectionFrequency(long metricCollectionFrequency) {
		this.metricCollectionFrequency = metricCollectionFrequency;
	}

	/** {@return the metrics} */
	public QueueWorkerMetrics<T> getMetrics() {
		return metrics;
	}

	/**
	 * Sets the metrics.
	 *
	 * @param metrics new metrics
	 */
	public void setMetrics(QueueWorkerMetrics<T> metrics) {
		this.metrics = metrics;
	}

	/**
	 * Get name of the worker The name must be unique in the cluster if the metrics
	 * enabled you can get metrics via event bus request with that event bus
	 * address: [NAME]-QUEUE-WORKER-METRICS
	 *
	 * @return the name
	 */
	public String getName() {
		return name;
	}

	/**
	 * Get name of the worker The name must be unique in the cluster if the metrics
	 * enabled you can get metrics via event bus request with that event bus
	 * address: [NAME]-QUEUE-WORKER-METRICS
	 *
	 * @param name name
	 */
	public void setName(String name) {
		this.name = name;
	}

	/** {@return the disposed} */
	public boolean disposed() {
		return disposed;
	}

	/**
	 * Get the Handler for execution timeout
	 * <p>
	 * When the {@link #getTimeOut()} is 0 then this timeout disabled
	 *
	 * @return the on time out
	 */
	public Handler<T> onTimeOut() {
		return onTimeOut;
	}

	/**
	 * Set the Handler for execution timeout
	 * <p>
	 * When the {@link #getTimeOut()} is 0 then this timeout disabled
	 *
	 * @param onTimeOut callback for the on time out event
	 */
	public void onTimeOut(Handler<T> onTimeOut) {
		this.onTimeOut = onTimeOut;
	}

	/**
	 * Gets the queue worker execution timeout in milliseconds
	 * <p>
	 * Default = 0 -> timeout disabled
	 * <p>
	 * If any execution not completed in {@link #getTimeOut()}, the
	 * {@link #onTimeOut} method automatically called and thread is interrupted
	 *
	 * @return the time out
	 */
	public long getTimeOut() {
		return timeOut;
	}

	/**
	 * Sets the queue worker execution timeout in milliseconds
	 * <p>
	 * Default = 0 -> timeout disabled
	 * <p>
	 * If any execution not completed in {@link #getTimeOut()}, the
	 * {@link #onTimeOut} method automatically called and thread is interrupted
	 *
	 * @param timeOut new time out
	 */
	public void setTimeOut(long timeOut) {
		this.timeOut = timeOut;
	}

}
