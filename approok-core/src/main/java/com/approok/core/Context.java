package com.approok.core;

import com.approok.core.documentation.ChannelSources;
import com.approok.cache.Caching;
import com.approok.core.app.AppRookConfig;
import com.approok.core.app.WiLabsConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.cluster.Cluster;
import com.approok.core.cluster.ClusterMessaging;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.eventbus.EventBus;
import com.approok.core.lang.LangProvider;
import com.approok.core.log.Logger;
import com.approok.core.socket.http.HttpServerDiagnostics;
import com.approok.core.socket.tcp.TCPServerDiagnostics;
import com.approok.core.traffic.TrafficDiagnostics;
import com.approok.core.traffic.PerformanceTrendCounters;
import com.approok.core.telemetry.TelemetryConfig.LiveTraffic;
import com.approok.core.telemetry.RuntimeTracer;
import com.approok.core.telemetry.TraceContext;
import com.approok.core.threading.AppRookThreadFactory;
import com.approok.core.worker.QueueManager;
import com.fasterxml.jackson.annotation.JsonIgnore;
import io.netty.channel.EventLoop;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.util.concurrent.GenericFutureListener;

import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Owns the context and worker event loop groups and exposes the application services.
 * Construction establishes the execution pools. Service access depends on application
 * bootstrap, so obtain the context from the deployed application before using cluster,
 * event bus or cache operations.
 * @author muharrem ugurelli
 */

public abstract class Context extends ClusterNode {

	private static final long serialVersionUID = -1412870091772787300L;

	/** Runtime version string exposed by the context. */
	public static final String APPROOK_VERSION = "1.0.0-SNAPSHOT";

	/** @deprecated Use {@link #APPROOK_VERSION}. */
	@Deprecated
	public static final String WILABS_VERSION = APPROOK_VERSION;

	/** Identifier. */
	private String id;
	/** Name. */
	private String name;
	/** Logger. */
	private Logger logger;
	/** Local node descriptor assigned by the runtime. */
	protected ClusterNode node;
	/** Cluster used by this context when deployed in clustered mode. */
	protected Cluster cluster;
	/** Event bus initialized by the runtime during deployment. */
	protected EventBus eventBus;
	/** Direct cluster messaging service assigned during deployment. */
	protected ClusterMessaging messageging;
	/** Cache registry and replication service installed during deployment. */
	protected Caching caching;
	/** Manager for application work queues. */
	protected QueueManager queueManager;
	private final transient TCPServerDiagnostics tcpServerDiagnostics = new TCPServerDiagnostics();
	private final transient ChannelSources channelSources =
			new ChannelSources();

	/**
	 * Returns the channel documentation sources bound to this runtime.
	 *
	 * @return the channel documentation registry for this context
	 */
	public ChannelSources channelSources() { return channelSources; }
	private final transient HttpServerDiagnostics httpServerDiagnostics = new HttpServerDiagnostics(this::performanceHistory);
	private transient volatile TrafficDiagnostics trafficDiagnostics;
	private transient volatile PerformanceTrendCounters performanceHistory;
	private transient volatile RuntimeTracer tracer;

	/** Event loop group for context tasks. */
	private MultiThreadIoEventLoopGroup contextEventLoopGroup;
	/** Event loop group for worker tasks. */
	private MultiThreadIoEventLoopGroup workerEventLoopGroup;

	/** Schedulies. */
	private final ConcurrentMap<Long, Schedule> mSchedulies = new ConcurrentHashMap<>();
	/** Schedule counter. */
	private final AtomicLong mScheduleCounter = new AtomicLong(0);
	/** Runtime configuration. */
	private WiLabsConfig wiLabsConfig;
	private transient volatile com.approok.core.socket.tcp.TcpMemoryBudget tcpMemory;

	/** {@return this runtime's shared receive budget, initialized on first transport use} */
	public final com.approok.core.socket.tcp.TcpMemoryBudget tcpMemoryBudget() {
		var current = tcpMemory;
		if (current != null) return current;
		synchronized (this) {
			if (tcpMemory == null) tcpMemory = new com.approok.core.socket.tcp.TcpMemoryBudget(getAppRookConfig().getTcpMemory());
			return tcpMemory;
		}
	}

	/** Locale. */
	private Locale locale;
	/** Lang provider. */
	private LangProvider langProvider;

	/**
	 * Creates the context and worker groups using thread counts from the configuration.
	 * @param appRookConfig application configuration used to size the executors
	 */
	public Context(AppRookConfig appRookConfig) {
		this(AppRookConfig.toLegacy(appRookConfig));
	}

	/**
	 * Creates the context and worker groups using thread counts from the configuration.
	 * @param wiLabsConfig application configuration used to size the executors
	 * @deprecated Use {@link #Context(AppRookConfig)} for new configurations.
	 */
	@Deprecated
	public Context(WiLabsConfig wiLabsConfig) {
		this.setWiLabsConfig(wiLabsConfig);
		setContextEventLoopGroup(new MultiThreadIoEventLoopGroup(getWiLabsConfig().getContextThreadCount(),
				new AppRookThreadFactory("wilabs-context"), NioIoHandler.newFactory()));
		
		setWorkerEventLoopGroup(new MultiThreadIoEventLoopGroup(getWiLabsConfig().getWorkerThreadCount(),
				new AppRookThreadFactory("wilabs-worker"), NioIoHandler.newFactory()));
		queueManager = new QueueManager(this);

	}

	/**
	 * Submits a callback to the context event loop group with a null argument.
	 * @param action brief task to run
	 */
	public void runOnContext(Handler<Void> action) {
		contextEventLoopGroup.execute(TraceContext.wrap(() -> action.handle(null)));
	}

	/**
	 * Submits a callback to the worker event loop group with a null argument.
	 * @param action task to run
	 */
	public void runOnWorker(Handler<Void> action) {
		getWorkerEventLoopGroup().execute(TraceContext.wrap(() -> action.handle(null)));
	}

	/** {@return the tracing adapter installed on this runtime, if any} */
	public RuntimeTracer tracer() {
		return tracer;
	}

	/**
	 * Installs the runtime's tracing adapter. Pass null to disable new spans.
	 *
	 * @param tracer the tracing adapter, or {@code null} to clear it
	 */
	public void tracer(RuntimeTracer tracer) {
		this.tracer = tracer;
	}

	/**
	 * Schedules a one-shot callback and removes its registration after the callback runs.
	 * The supplied group stays under the caller's ownership, including when the timer is cancelled.
	 *
	 * @param action callback invoked with {@code null}
	 * @param eventLoopGroup group on which to schedule the callback
	 * @param delayTime delay in milliseconds
	 * @return timer ID for {@link #cancel(long)}
	 */
	public long timer(Handler<Void> action, EventLoopGroup eventLoopGroup, long delayTime) {
		long id = mScheduleCounter.getAndIncrement();
		ScheduledFuture<?> schedule = eventLoopGroup.schedule(new Runnable() {
			@Override
			public void run() {
				try {
					action.handle(null);
				} finally {
					cancel(id);
				}
			}
		}, delayTime, TimeUnit.MILLISECONDS);
		mSchedulies.put(id, () -> schedule.cancel(false));
		if (schedule.isDone()) {
			cancel(id);
		}
		return id;
	}

	/**
	 * Schedules a one-shot callback on the context event loop group.
	 *
	 * @param action the callback to schedule
	 * @param delayTime the delay in milliseconds
	 * @return the timer ID, which can be used to cancel the callback
	 */
	public long timer(Handler<Void> action, long delayTime) {
		return timer(action, contextEventLoopGroup, delayTime);
	}

	/**
	 * Schedules a fixed-rate callback on the context event loop group.
	 * @param action non-null callback, invoked with null
	 * @param initialDelay delay before the first invocation in milliseconds
	 * @param period positive interval in milliseconds
	 * @return schedule ID for {@link #cancel(long)}
	 */
	public long periodic(Handler<Void> action, long initialDelay, long period) {
		long id = mScheduleCounter.getAndIncrement();
		ScheduledFuture<?> future = contextEventLoopGroup.scheduleAtFixedRate(() -> {
			try {
				action.handle(null);
			} catch (Throwable failure) {
				logScheduledFailure(failure);
			}
		}, initialDelay, period, TimeUnit.MILLISECONDS);
		mSchedulies.put(id, () -> future.cancel(false));
		return id;
	}

	/**
	 * Checks at a fixed rate on a context event loop. A return without a result or an
	 * exception consumes an attempt. Exhaustion reports a {@link RetryExhaustedException}.
	 * Explicit completion delivers the result on the calling thread. For work whose result
	 * arrives after the check returns, use {@link #retryAsync}.
	 *
	 * {@snippet :
	 * import com.approok.core.AppRookRetry;
	 * import com.approok.core.Context;
	 * import java.util.function.Supplier;
	 *
	 * static long retryLookup(Context context, Supplier<String> lookup) {
	 *     return context.retry(new AppRookRetry<String>() {
	 *         @Override public void run() {
	 *             String value = lookup.get();
	 *             if (value != null) {
	 *                 complete(value);
	 *             }
	 *         }
	 *     }, result -> {
	 *         if (result.succeeded()) {
	 *             System.out.println(result.result());
	 *         }
	 *     }, 3, 100);
	 * }
	 * }
	 *
	 * @param <T> successful result type
	 * @param task non-null check dedicated to this retry
	 * @param action receives the terminal result, or {@code null} to ignore it
	 * @param maxAttempts positive maximum number of attempts
	 * @param delayMillis positive initial delay and repeat interval in milliseconds
	 * @return schedule ID for {@link #cancel(long)}
	 * @throws IllegalArgumentException if the attempt limit or delay is not positive
	 * @throws NullPointerException if the task is null
	 */
	public <T> long retry(RetryTask<T> task, Handler<AsyncResult<T>> action, int maxAttempts, int delayMillis) {
		return startPeriodicRetry(task, action, maxAttempts, delayMillis);
	}

	/**
	 * Schedules a legacy periodic check, installing its handler through
	 * {@link WiRetry#onComplate(Handler)}.
	 *
	 * @param <T> successful result type
	 * @param task non-null legacy check dedicated to this retry
	 * @param action receives the terminal result, or {@code null} to ignore it
	 * @param maxAttempts positive maximum number of attempts
	 * @param delayMillis positive initial delay and repeat interval in milliseconds
	 * @return schedule ID for {@link #cancel(long)}
	 * @deprecated Use {@link #retry(RetryTask, Handler, int, int)}.
	 */
	@Deprecated
	public <T> long retry(WiRetry<T> task, Handler<AsyncResult<T>> action, int maxAttempts, int delayMillis) {
		return startPeriodicRetry(task, action, maxAttempts, delayMillis);
	}

	private <T> long startPeriodicRetry(RetryTask<T> task, Handler<AsyncResult<T>> action,
			int maxAttempts, int delayMillis) {
		Objects.requireNonNull(task, "task");
		validateRetry(maxAttempts, delayMillis);
		long id = mScheduleCounter.getAndIncrement();
		PeriodicRetry<T> schedule = new PeriodicRetry<>(id, task, action, maxAttempts);
		mSchedulies.put(id, schedule);
		try {
			schedule.start(delayMillis);
		} catch (RuntimeException | Error failure) {
			mSchedulies.remove(id, schedule);
			throw failure;
		}
		return id;
	}

	/**
	 * Runs one asynchronous attempt at a time on a context event loop. The task starts work
	 * and returns promptly. Each attempt waits for its own {@link RetryAttempt} signal.
	 * A retry signal or a thrown exception consumes an attempt. Exhaustion reports a
	 * {@link RetryExhaustedException}. A signal must arrive within the attempt timeout.
	 * An expired attempt ends the operation with a {@link TimeoutException}. The result
	 * handler runs on the selected event loop. A full loop queue can defer delivery until
	 * the attempt deadline. If the loop terminates first, the retry is cancelled and the
	 * result handler is skipped.
	 * Cancellation and timeout leave any underlying work under the caller's ownership.
	 *
	 * {@snippet :
	 * import com.approok.core.Context;
	 * import com.approok.core.async.AsyncResult;
	 * import com.approok.core.async.Handler;
	 *
	 * static long retryLookup(Context context, Handler<Handler<AsyncResult<String>>> lookup,
	 *                         Handler<AsyncResult<String>> done) {
	 *     return context.<String>retryAsync(attempt -> lookup.handle(result -> {
	 *         if (result.failed()) {
	 *             attempt.fail(result.cause());
	 *         } else if (result.result() == null) {
	 *             attempt.retry();
	 *         } else {
	 *             attempt.complete(result.result());
	 *         }
	 *     }), done, 3, 100, 1000);
	 * }
	 * }
	 *
	 * @param <T> successful result type
	 * @param task non-null callback that starts the work for one attempt
	 * @param action receives the terminal result, or {@code null} to ignore it
	 * @param maxAttempts positive maximum number of attempts
	 * @param delayMillis positive delay before the first and each subsequent attempt in milliseconds
	 * @param attemptTimeoutMillis positive time allowed for each attempt to signal in milliseconds
	 * @return schedule ID for {@link #cancel(long)}
	 * @throws IllegalArgumentException if the attempt limit, delay or timeout is not positive
	 * @throws NullPointerException if the task is null
	 */
	public <T> long retryAsync(Handler<RetryAttempt<T>> task, Handler<AsyncResult<T>> action,
			int maxAttempts, long delayMillis, long attemptTimeoutMillis) {
		Objects.requireNonNull(task, "task");
		validateRetry(maxAttempts, delayMillis);
		if (attemptTimeoutMillis <= 0) {
			throw new IllegalArgumentException("attemptTimeoutMillis must be positive");
		}
		long id = mScheduleCounter.getAndIncrement();
		AsyncRetry<T> schedule = new AsyncRetry<>(id, task, action, maxAttempts, delayMillis, attemptTimeoutMillis);
		mSchedulies.put(id, schedule);
		try {
			schedule.start();
		} catch (RejectedExecutionException failure) {
			schedule.discard();
			throw failure;
		}
		return id;
	}

	private static void validateRetry(int maxAttempts, long delayMillis) {
		if (maxAttempts <= 0) {
			throw new IllegalArgumentException("maxAttempts must be positive");
		}
		if (delayMillis <= 0) {
			throw new IllegalArgumentException("delayMillis must be positive");
		}
	}

	/**
	 * Removes the schedule and cancels its future without interrupting running work. If
	 * cancellation removes a retry before it completes, its result callback is skipped.
	 * An unknown or already removed ID has no effect.
	 *
	 * @param scheduleId identifier returned by a scheduling method
	 */
	public void cancel(long scheduleId) {
		Schedule schedule = mSchedulies.remove(scheduleId);
		if (schedule != null) {
			schedule.cancel();
		}

	}

	/**
	 * Starts the already configured cluster and forwards its startup outcome.
	 *
	 * @param handler receives the started cluster or the reported startup failure
	 */
	public void joinCluster(Handler<AsyncResult<Cluster>> handler) {
		cluster.start(handlerStart -> {
			if (handlerStart.succeeded()) {
				handler.handle(Future.succeededFuture(handlerStart.result()));
			} else {
				handler.handle(Future.failedFuture(handlerStart.cause()));
			}
		});
	}

	/**
	 * Initializes the already assigned event bus. Construction determines whether the bus
	 * is cluster-backed. The handler is invoked inline.
	 *
	 * @param clustered mode supplied by the runtime during initialization
	 * @param handler receives successful initialization or a reported exception
	 */
	public void initEventBus(boolean clustered, Handler<AsyncResult<Void>> handler) {
		try {
			eventBus.init(clustered);
			handler.handle(Future.succeededFuture());

		} catch (Exception e) {
			handler.handle(Future.failedFuture(e));
		}

	}

	/**
	 * Returns the assigned local node identifier.
	 *
	 * @return the node identifier, or {@code null} before assignment
	 */
	public String getId() {
		return id;
	}

	/**
	 * Sets the local node identity. Set it before services register under the identity.
	 *
	 * @param id node identifier
	 */
	public void setId(String id) {
		this.id = id;
	}

	/**
	 * Returns the context logger, creating a console logger on first use if none is assigned.
	 *
	 * @return active logger
	 */
	public Logger logger() {
		if (logger == null) {
			logger = Logger.create();
			logger.addConsoleOutputProvider();
		}
		return logger;
	}

	/**
	 * Sets the context logger used by subsequent calls.
	 *
	 * @param logger logger to use, or {@code null} to restore lazy console creation
	 */
	public void logger(Logger logger) {
		this.logger = logger;
	}

	/**
	 * Returns the assigned application or node name.
	 *
	 * @return the name, or {@code null} before assignment
	 */
	public String getName() {
		return name;
	}

	/**
	 * Sets the name exposed by this context.
	 *
	 * @param name application or node name
	 */
	public void setName(String name) {
		this.name = name;
	}

	/**
	 * Returns the cluster configured for this context.
	 *
	 * @return assigned cluster, or {@code null} when absent
	 */
	public Cluster cluster() {
		return cluster;
	}

	/**
	 * Assigns the cluster reference used by {@link #joinCluster(Handler)}.
	 *
	 * @param cluster cluster instance, or {@code null} to clear the reference
	 */
	public void cluster(Cluster cluster) {
		this.cluster = cluster;
	}

	/**
	 * Returns the runtime cache service. Use it after application deployment.
	 *
	 * @return cache service, or {@code null} before installation
	 */
	public Caching caching() {
		return caching;
	}

	/**
	 * Returns the runtime event bus. Use it after application deployment.
	 *
	 * @return event bus, or {@code null} before installation
	 */
	public EventBus eventBus() {
		return eventBus;
	}

	/**
	 * Returns the service for direct messages to cluster nodes.
	 *
	 * @return cluster messaging service, or {@code null} before installation
	 */
	public ClusterMessaging messaging() {
		return messageging;
	}

	/**
	 * Returns the runtime queue manager.
	 *
	 * @return queue manager, or {@code null} before installation
	 */
	public QueueManager queueManager() {
		return queueManager;

	}

	/**
	 * Returns the listener inventory and counters for this runtime.
	 *
	 * @return the runtime's TCP listener diagnostics
	 */
	public TCPServerDiagnostics tcpServerDiagnostics() {
		return tcpServerDiagnostics;
	}

	/**
	 * Returns the HTTP listener inventory and metrics for this runtime.
	 *
	 * @return the runtime's HTTP listener diagnostics
	 */
	public HttpServerDiagnostics httpServerDiagnostics() {
		return httpServerDiagnostics;
	}

	/**
	 * {@return the runtime's protocol counters, or {@code null} when performance history is disabled}
	 */
	public PerformanceTrendCounters performanceHistory() {
		var history = performanceHistory;
		if (history != null) return history;
		var telemetry = getAppRookConfig().getTelemetryConfig();
		var config = telemetry == null ? null : telemetry.performance();
		if (config == null || !config.enabled()) return null;
		synchronized (this) {
			if (performanceHistory == null) performanceHistory = new PerformanceTrendCounters(config,
					new PerformanceTrendCounters.Settings(config.httpEnabled() && nodeType() != com.approok.core.type.NodeType.ManagementApp,
							config.eventBusEnabled()));
			return performanceHistory;
		}
	}

	/**
	 * Returns the rolling traffic counters for this runtime.
	 *
	 * @return the runtime's traffic diagnostics
	 */
	public TrafficDiagnostics trafficDiagnostics() {
		var diagnostics = trafficDiagnostics;
		if (diagnostics != null) return diagnostics;
		synchronized (this) {
			if (trafficDiagnostics == null) {
				var telemetry = getAppRookConfig().getTelemetryConfig();
				var live = telemetry == null || telemetry.liveTraffic() == null ? LiveTraffic.defaults() : telemetry.liveTraffic();
				trafficDiagnostics = new TrafficDiagnostics(live, telemetry == null ? null : telemetry.trends());
			}
			return trafficDiagnostics;
		}
	}

	/**
	 * Wall clock used for telemetry calendar periods. The default is the system time.
	 *
	 * @return the clock used for calendar-based telemetry
	 */
	public java.time.Clock telemetryCalendarClock() {
		return java.time.Clock.systemUTC();
	}

	/**
	 * Returns the local cluster node descriptor associated with this context.
	 *
	 * @return local node, or {@code null} before assignment
	 */
	public ClusterNode getNode() {
		return node;
	}

	@Override
	public String id() {
		return id;
	}

	@Override
	public String name() {
		return name;
	}

	/** {@return the live runtime settings} */
	@JsonIgnore
	public AppRookConfig getAppRookConfig() {
		return AppRookConfig.fromLegacy(getWiLabsConfig());
	}

	/**
	 * Replaces the runtime settings reference for subsequent consumers.
	 * @param appRookConfig the runtime settings
	 */
	@JsonIgnore
	public void setAppRookConfig(AppRookConfig appRookConfig) {
		setWiLabsConfig(AppRookConfig.toLegacy(appRookConfig));
	}

	/**
	 * Returns the runtime settings currently held by the context.
	 *
	 * @return live settings
	 * @deprecated Use {@link #getAppRookConfig()}.
	 */
	@Deprecated
	public WiLabsConfig getWiLabsConfig() {
		return wiLabsConfig;
	}

	/**
	 * Replaces the runtime settings reference. The event loop groups are created separately.
	 *
	 * @param wiLabsConfig settings for subsequent consumers
	 * @deprecated Use {@link #setAppRookConfig(AppRookConfig)}.
	 */
	@Deprecated
	public void setWiLabsConfig(WiLabsConfig wiLabsConfig) {
		this.wiLabsConfig = wiLabsConfig;
	}

	/**
	 * Returns the group used by {@link #runOnWorker(Handler)}.
	 *
	 * @return active worker event loop group
	 */
	public MultiThreadIoEventLoopGroup getWorkerEventLoopGroup() {
		return workerEventLoopGroup;
	}

	/**
	 * Replaces the group used for subsequent worker submissions. This assignment leaves disposal
	 * of the old group to the caller.
	 *
	 * @param workerEventLoopGroup replacement group
	 */
	public void setWorkerEventLoopGroup(MultiThreadIoEventLoopGroup workerEventLoopGroup) {
		this.workerEventLoopGroup = workerEventLoopGroup;
	}

	private interface Schedule {
		void cancel();
	}

	private <T> void finishRetry(long id, Schedule schedule, Handler<AsyncResult<T>> action, AsyncResult<T> result) {
		if (mSchedulies.remove(id, schedule)) {
			schedule.cancel();
			if (action != null) {
				action.handle(result);
			}
		}
	}

	private void logScheduledFailure(Throwable failure) {
		logger().error("Scheduled task action failed -> " + failure);
		failure.printStackTrace();
	}

	private final class PeriodicRetry<T> implements Schedule, Runnable {
		private final long id;
		private final RetryTask<T> task;
		private final Handler<AsyncResult<T>> action;
		private final int maxAttempts;
		private ScheduledFuture<?> future;
		private int attempts;
		private Throwable lastFailure;

		PeriodicRetry(long id, RetryTask<T> task, Handler<AsyncResult<T>> action, int maxAttempts) {
			this.id = id;
			this.task = task;
			this.action = action;
			this.maxAttempts = maxAttempts;
		}

		void start(int delayMillis) {
			task.setCompletionHandler(result -> finishRetry(id, this, action, result));
			synchronized (this) {
				if (mSchedulies.get(id) == this) {
					future = contextEventLoopGroup.scheduleAtFixedRate(this, delayMillis, delayMillis, TimeUnit.MILLISECONDS);
				}
			}
		}

		@Override public synchronized void cancel() {
			if (future != null) {
				future.cancel(false);
			}
		}

		@Override public void run() {
			if (mSchedulies.get(id) != this) {
				return;
			}
			try {
				try {
					task.run();
				} catch (Throwable failure) {
					lastFailure = failure;
					throw failure;
				} finally {
					if (++attempts == maxAttempts) {
						finishRetry(id, this, action, Future.failedFuture(new RetryExhaustedException(attempts, lastFailure)));
					}
				}
			} catch (Throwable failure) {
				logScheduledFailure(failure);
			}
		}
	}

	private final class AsyncRetry<T> implements Schedule {
		private final EventLoop loop = contextEventLoopGroup.next();
		private final long id;
		private final Handler<RetryAttempt<T>> task;
		private final Handler<AsyncResult<T>> action;
		private final int maxAttempts;
		private final long delayMillis;
		private final long attemptTimeoutMillis;
		private final long attemptTimeoutNanos;
		private final GenericFutureListener<io.netty.util.concurrent.Future<Object>> onLoopTermination =
				ignored -> discard();
		private volatile ScheduledFuture<?> pending;
		private int attempts;
		private Throwable lastFailure;

		AsyncRetry(long id, Handler<RetryAttempt<T>> task, Handler<AsyncResult<T>> action,
				int maxAttempts, long delayMillis, long attemptTimeoutMillis) {
			this.id = id;
			this.task = task;
			this.action = action;
			this.maxAttempts = maxAttempts;
			this.delayMillis = delayMillis;
			this.attemptTimeoutMillis = attemptTimeoutMillis;
			this.attemptTimeoutNanos = TimeUnit.MILLISECONDS.toNanos(attemptTimeoutMillis);
		}

		void start() {
			loop.terminationFuture().addListener(onLoopTermination);
			if (isActive()) {
				loop.execute(() -> schedule(this::runAttempt, delayMillis));
			} else {
				cancel();
			}
		}

		private boolean isActive() {
			return mSchedulies.get(id) == this;
		}

		@Override public void cancel() {
			loop.terminationFuture().removeListener(onLoopTermination);
			cancelTimer();
		}

		private void cancelTimer() {
			var timer = pending;
			if (timer != null) {
				try {
					timer.cancel(false);
				} catch (RejectedExecutionException ignored) {
					// Netty marks it cancelled before submitting the timer removal.
				}
			}
		}

		private void discard() {
			if (mSchedulies.remove(id, this)) {
				cancel();
			}
		}

		// The event loop installs timers. Cancellation may remove the registration from any thread.
		private boolean schedule(Runnable callback, long delay) {
			if (!isActive()) {
				return false;
			}
			try {
				pending = loop.schedule(callback, delay, TimeUnit.MILLISECONDS);
			} catch (RejectedExecutionException failure) {
				discard();
				return false;
			}
			if (!isActive()) {
				cancelTimer();
				return false;
			}
			return true;
		}

		private void runAttempt() {
			var attempt = new Attempt(attempts + 1);
			if (schedule(attempt::onDeadline, attemptTimeoutMillis)) {
				attempts++;
				try {
					task.handle(attempt);
				} catch (Throwable failure) {
					attempt.decide(null, failure);
				}
			}
		}

		private void settle(AsyncResult<T> terminal, Throwable failure) {
			if (!isActive()) {
				return;
			}
			if (terminal != null) {
				finishRetry(id, this, action, terminal);
				return;
			}
			if (failure != null) {
				lastFailure = failure;
			}
			if (attempts == maxAttempts) {
				finishRetry(id, this, action, Future.failedFuture(new RetryExhaustedException(attempts, lastFailure)));
			} else {
				cancelTimer();
				schedule(this::runAttempt, delayMillis);
			}
		}

		private record Decision<T>(AsyncResult<T> terminal, Throwable failure) {}

		private final class Attempt implements RetryAttempt<T> {
			private final int number;
			private final long startedAt = System.nanoTime();
			private final AtomicReference<Decision<T>> decision = new AtomicReference<>();
			private boolean delivered;

			Attempt(int number) {
				this.number = number;
			}

			@Override public void complete(T value) {
				decide(Future.succeededFuture(value), null);
			}

			@Override public void retry() {
				decide(null, null);
			}

			@Override public void fail(Throwable cause) {
				decide(Future.failedFuture(cause), null);
			}

			private void decide(AsyncResult<T> terminal, Throwable failure) {
				long elapsed = System.nanoTime() - startedAt;
				if (!isActive()) {
					return;
				}
				Decision<T> signal = elapsed >= attemptTimeoutNanos ? timeoutDecision() : new Decision<>(terminal, failure);
				if (decision.compareAndSet(null, signal)) {
					try {
						// Process signals after the task returns, including signals made inline.
						loop.execute(this::deliver);
					} catch (RejectedExecutionException ignored) {
						// The deadline timer delivers the saved signal when the loop can run again.
					}
				}
			}

			private void onDeadline() {
				decision.compareAndSet(null, timeoutDecision());
				deliver();
			}

			private Decision<T> timeoutDecision() {
				return new Decision<>(Future.failedFuture(new TimeoutException("Retry attempt " + number
						+ " timed out after " + attemptTimeoutMillis + " ms")), null);
			}

			private void deliver() {
				if (!delivered) {
					delivered = true;
					Decision<T> selected = decision.get();
					settle(selected.terminal(), selected.failure());
				}
			}
		}
	}

	/**
	 * Returns the group used by context callbacks and default timers.
	 *
	 * @return active context event loop group
	 */
	public MultiThreadIoEventLoopGroup getContextEventLoopGroup() {
		return contextEventLoopGroup;
	}

	/**
	 * Changes where new context callbacks and default timers are scheduled. Existing scheduled
	 * work remains on the previous group. The caller is responsible for releasing that group.
	 *
	 * @param contextEventLoopGroup replacement group
	 */
	public void setContextEventLoopGroup(MultiThreadIoEventLoopGroup contextEventLoopGroup) {
		this.contextEventLoopGroup = contextEventLoopGroup;
	}

	/**
	 * Returns the provider used for localized strings.
	 *
	 * @return language provider, or {@code null} if unset
	 */
	public LangProvider lang() {
		return langProvider;
	}

	/**
	 * Assigns the provider used for future localized lookups.
	 *
	 * @param langProvider provider, or {@code null} to clear it
	 */
	public void setLangProvider(LangProvider langProvider) {
		this.langProvider = langProvider;
	}

	/**
	 * Returns the context locale last assigned with {@link #setLocale(Locale)}.
	 *
	 * @return assigned locale, or {@code null} if none has been set
	 */
	public Locale getLocale() {
		return locale;
	}

	/**
	 * Sets the context locale and forwards it to the currently assigned language provider.
	 *
	 * @param locale locale to use for localized lookup
	 */
	public void setLocale(Locale locale) {
		this.locale = locale;
		if (langProvider != null) {
			langProvider.locale(locale);

		}
	}

}
