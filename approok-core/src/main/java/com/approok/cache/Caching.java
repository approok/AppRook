package com.approok.cache;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Optional;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.LinkedHashSet;
import java.util.stream.Collectors;

import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Futures;
import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.Cluster;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.TCPMessage;
import com.approok.core.socket.spi.TopologyChangeHandler;
import com.approok.core.type.AsyncMessageStatus;
import com.approok.core.type.CacheMode;
import com.approok.core.type.QueueCapacityMode;
import com.approok.core.type.TcpMessageCode;
import com.approok.core.type.TopologyChangeEventType;

/**
 * Registry of named caches for a runtime context. Obtain it from a deployed application and
 * use the create-or-get methods to associate a name with a cache. Use the same name, cache
 * kind and value type on subsequent lookups. The registry owns its snapshot service and
 * coordinates replication and recovery for distributed caches.
 *
 * {@snippet :
 * import com.approok.cache.CacheConfig;
 * import com.approok.cache.Caching;
 * import com.approok.core.type.CacheMode;
 *
 * static void cacheStatus(Caching caching) {
 *     CacheConfig<String> config = new CacheConfig<String>("status").setCacheMode(CacheMode.LOCAL);
 *     caching.createOrGetCache(config, cache -> cache.put("state", "ready"));
 * }
 * }
 */
@SuppressWarnings("unchecked")
public class Caching {

	private Cluster cluster;
	private Context context;
	private Map<String, WiCache<?>> caches;
    private final CacheMessageHandler cacheMessageHandler;
    private final CacheReplicationQueue replicationQueue = new CacheReplicationQueue(this);
    private final CacheAggregates aggregates = new CacheAggregates(this);
    private final CacheSnapshots snapshots = new CacheSnapshots(this);
    private final PartitionPlacements partitionPlacements = new PartitionPlacements(this);
    private final PartitionData partitionData = new PartitionData(this, partitionPlacements);
    /** {@return the snapshot service attached to this registry} */
    public CacheSnapshots snapshots() { return snapshots; }
    CacheAggregates aggregates() { return aggregates; }
    CacheReplicationQueue replicationQueue() { return replicationQueue; }

    /**
     * Plans real partition placement with built-in key encoding. This operation uses the
     * current store group and persistent identities and does not register or write a cache.
     * @param config enabled map cache partitioning configuration
     * @return placement plan for the observed membership
     */
    public PartitionLayout planPartitions(CacheConfig<?> config) {
        return planPartitions(config, PartitionKeyStrategy.builtIn());
    }

    /**
     * Plans real partition placement with an application-supplied versioned key encoder.
     * @param config enabled map cache partitioning configuration
     * @param keyStrategy encoder matching the configured identifier
     * @return placement plan for the observed membership
     */
    public PartitionLayout planPartitions(CacheConfig<?> config, PartitionKeyStrategy keyStrategy) {
        if (!clustered || config.getCacheMode() != CacheMode.PARTITIONED || config instanceof QueueCacheConfig<?>)
            throw new IllegalArgumentException("Partition planning requires a clustered PARTITIONED map cache");
        PartitioningConfig options = config.getPartitioning();
        if (options == null || !options.isEnabled())
            throw new IllegalArgumentException("Partitioning must be enabled to plan a layout");
        List<PartitionLayout.Store> stores = new ArrayList<>();
        String attribute = options.getFailureDomainAttribute();
        for (ClusterNode node : getNodesByGroup(config.getStoreGroup(), true)) {
            String identity = node.getCacheReplicationIdentity();
            if (identity == null || identity.isBlank()) continue;
            Object label = attribute == null || node.getAttributes() == null ? null : node.getAttributes().get(attribute);
            stores.add(new PartitionLayout.Store(identity, label instanceof String text ? text : null));
        }
        return PartitionLayout.plan(options, stores, keyStrategy);
    }

    /**
     * Commits the initial partition placement on the explicitly configured authority.
     * Repeated calls return the recorded placement even if cluster membership has changed.
     * @param config enabled PARTITIONED map cache configuration
     * @param keyStrategy encoder matching the configured identifier
     * @return placement after the journal commit, or a failure
     */
    public Future<PartitionPlacement> publishPartitionPlacement(CacheConfig<?> config, PartitionKeyStrategy keyStrategy) {
        return partitionPlacements.publish(config, keyStrategy);
    }

    /**
     * Commits the initial partition placement with the built-in key strategy.
     * @param config enabled PARTITIONED map cache configuration
     * @return placement after the journal commit, or a failure
     */
    public Future<PartitionPlacement> publishPartitionPlacement(CacheConfig<?> config) {
        return publishPartitionPlacement(config, PartitionKeyStrategy.builtIn());
    }

    /**
     * Resolves the committed placement from the configured authority.
     * @param config enabled PARTITIONED map cache configuration
     * @return the matching placement, or a failure if the authority or layout is unavailable
     */
    public Future<PartitionPlacement> resolvePartitionPlacement(CacheConfig<?> config) {
        return partitionPlacements.resolve(config);
    }

    /**
     * Serves a cluster member's lookup after the communication layer validates its connection.
     * @param message partition placement lookup request
     * @return the encoded placement. The caller releases the returned buffer after sending it.
     */
    public Future<Buffer> receivePartitionPlacement(AbstractInteractMessage message) {
        return partitionPlacements.receive(message);
    }

    /**
     * Opens an asynchronous map handle against a published partition placement. The assigned stores
     * must prepare their local partition journals before serving data.
     * @param config enabled partitioned map cache configuration
     * @param valueType type used to decode JSON values
     * @param <V> cache value type
     * @return partitioned cache handle
     */
    public <V> Future<PartitionedCache<V>> openPartitionedCache(CacheConfig<V> config, Class<V> valueType) {
        return partitionData.open(config, valueType);
    }

    /**
     * Dispatches a data request from a currently connected cluster member.
     * @param message data request
     * @return encoded partition data reply
     */
    public Future<Buffer> receivePartitionData(AbstractInteractMessage message) {
        return partitionData.receive(message);
    }

    /**
     * Prepares the local shard of an assigned store from the published placement.
     * @param config enabled partitioned map cache configuration
     * @param partition logical partition number
     * @return success after the local partition journal is ready
     */
    public Future<Void> preparePartitionStore(CacheConfig<?> config, int partition) {
        return partitionPlacements.prepareStore(config, partition);
    }

    /**
     * Transfers one partition to an existing replica from the configured layout authority.
     * Retry with the same arguments after a failed or lost response.
     * @param config enabled partitioned map cache configuration
     * @param partition logical partition number
     * @param currentTerm expected primary authority term of that partition
     * @param targetIdentity persistent cache identity of an existing replica
     * @return updated placement once the primary and replicas have installed it
     */
    public Future<PartitionPlacement> transferPartitionPrimary(CacheConfig<?> config, int partition,
                                                               long currentTerm, String targetIdentity) {
        return partitionPlacements.transfer(config, partition, currentTerm, targetIdentity);
    }

    /**
     * Dispatches a partition primary transfer command on a validated cluster connection.
     * @param message transfer command
     * @return a reply containing the verified sequence
     */
    public Future<Buffer> receivePartitionTransfer(AbstractInteractMessage message) {
        return partitionPlacements.receiveTransfer(message);
    }

    Future<PartitionPrimaryJournal> openPartition(CacheConfig<?> config, int partition) {
        return partitionPlacements.openPartition(config, partition);
    }

    synchronized CachePersistence partitionPlacementPersistence() {
        initializePersistence();
        if (persistence == null) throw new IllegalStateException("Partition placement requires durable cache storage");
        return persistence;
    }

    // Registration and partition publication use the same lock for the name claim only.
    // Partition WAL I/O happens on the placement executor after releasing this monitor.
    private final Set<String> partitionClaims = new HashSet<>();

    synchronized void claimPartitionName(String name) {
        CachePersistence store = partitionPlacementPersistence();
        if (caches.containsKey(name) || durableCaches.containsKey(name) || store.hasLegacyJournal(name))
            throw new IllegalStateException("Existing cache requires a data migration before partition placement");
        if (!partitionClaims.add(name)) throw new IllegalStateException("Partition name already opening: " + name);
    }

    synchronized void releasePartitionName(String name) { partitionClaims.remove(name); }

    synchronized void acceptResolvedPlacement(String name) {
        if (caches.containsKey(name) || durableCaches.containsKey(name))
            throw new IllegalStateException("Existing cache requires a data migration before partition placement");
        if (getContext().getAppRookConfig().getCachePersistenceDirectory() != null) {
            CachePersistence store = partitionPlacementPersistence();
            if (store.hasLegacyJournal(name))
                throw new IllegalStateException("Existing cache journal requires a data migration before partition placement");
            store.rememberPartitionName(name);
        }
    }

    private void checkLegacyName(String name) {
        if (!clustered || getContext().getAppRookConfig().getCachePersistenceDirectory() == null) return;
        initializePersistence();
        if (partitionClaims.contains(name) || persistence.ownsPartitionName(name))
            throw new IllegalStateException("Partitioned cache requires a data migration before legacy registration: " + name);
    }

    /**
     * Retries the blocked replication queue for a remote node after the underlying failure is
     * corrected. Retained entries keep their order.
     *
     * @param nodeId remote node whose queue should resume
     */
    public void retryRemoteCacheQueue(String nodeId) { replicationQueue().nodeReady(nodeId, true); }
    private CachePersistence persistence;
    private final Map<String, CacheWrapper<?>> durableCaches = new HashMap<>();
    private boolean persistenceInitialized;
    private volatile boolean replicationClosed;
    private final com.approok.core.async.Promise<Void> replicationStopped = com.approok.core.async.Promise.promise();
    private final Map<String, ClusterNode> durableMembers = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, Set<CachePrimaryHandoff>> handoffWatches = new HashMap<>();
    private final Set<CachePrimaryHandoff> handoffReady = new LinkedHashSet<>();
    private final Object handoffLock = new Object();
    private int activeHandoffs;
    private boolean membersSeeded;

    ClusterNode durableMember(String identity) {
        if (identity == null) return null;
        if (identity.equals(getContext().getCacheReplicationIdentity())) return getContext();
        synchronized (handoffLock) {
            if (!membersSeeded) {
                if (cluster != null && cluster.getNodes() != null) for (ClusterNode member : cluster.getNodes().values())
                    if (member.getCacheReplicationIdentity() != null) durableMembers.put(member.getCacheReplicationIdentity(), member);
                membersSeeded = true;
            }
        }
        return durableMembers.get(identity);
    }
    void watchHandoff(CachePrimaryHandoff handoff, Set<String> old, Set<String> next) {
        synchronized (handoffLock) {
            for (String identity : old) if (!next.contains(identity)) {
                Set<CachePrimaryHandoff> watchers = handoffWatches.get(identity);
                if (watchers != null) { watchers.remove(handoff); if (watchers.isEmpty()) handoffWatches.remove(identity); }
            }
            for (String identity : next) handoffWatches.computeIfAbsent(identity, ignored -> new HashSet<>()).add(handoff);
        }
    }
    private void handoffMemberChanged(ClusterNode node, boolean left) {
        if (node.getCacheReplicationIdentity() == null) return;
        String identity = node.getCacheReplicationIdentity();
        if (left) durableMembers.remove(identity, node); else durableMembers.put(identity, node);
        List<CachePrimaryHandoff> affected;
        synchronized (handoffLock) { affected = new ArrayList<>(handoffWatches.getOrDefault(identity, Set.of())); }
        affected.forEach(CachePrimaryHandoff::memberChanged);
    }
    void requestHandoff(CachePrimaryHandoff handoff) {
        synchronized (handoffLock) { handoffReady.add(handoff); }
        dispatchHandoffs();
    }
    private void dispatchHandoffs() {
        List<CachePrimaryHandoff> dispatch = new ArrayList<>();
        synchronized (handoffLock) {
            while (!replicationClosed && activeHandoffs < 16 && !handoffReady.isEmpty()) {
                var first = handoffReady.iterator(); dispatch.add(first.next()); first.remove(); activeHandoffs++;
            }
        }
        for (CachePrimaryHandoff handoff : dispatch) {
            java.util.concurrent.atomic.AtomicBoolean released = new java.util.concurrent.atomic.AtomicBoolean();
            Runnable release = () -> {
                if (!released.compareAndSet(false, true)) return;
                synchronized (handoffLock) { activeHandoffs--; }
                dispatchHandoffs();
            };
            try { getContext().runOnContext(ignored -> handoff.drive(release)); }
            catch (RuntimeException error) { release.run(); getContext().logger().error(error); }
        }
    }

    /**
     * Initializes journal configuration once before discovery advertises the node. Durable state
     * is loaded as named caches register.
     *
     * @throws IllegalStateException if replication was already closed
     */
    public synchronized void initializePersistence() {
        if (replicationClosed) throw new IllegalStateException("Cache replication is closed");
        if (!persistenceInitialized) {
            if (getContext().getAppRookConfig().getCachePersistenceDirectory() != null)
                persistence = new CachePersistence(getContext());
            persistenceInitialized = true;
        }
    }
    /**
     * Stops replication and closes snapshots, primary handoffs, and durable stores. Repeated
     * calls return immediately. On a runtime loop, partition WAL cleanup can finish asynchronously.
     * Use {@link #closeReplicationAsync()} to observe lock release before restarting the node.
     *
     * @throws IllegalStateException if a close failed, with underlying errors attached as suppressed exceptions
     */
    public void closeReplication() {
        if (replicationClosed) return;
        Future<Void> closing = closeReplicationAsync();
        if (!closing.isComplated()) {
            if (partitionPlacements.onWorkerThread() || Thread.currentThread() instanceof com.approok.core.threading.WiThread
                    || Thread.currentThread() instanceof io.netty.util.concurrent.FastThreadLocalThread) {
                closing.onFailure(error -> getContext().logger().error(error));
                return;
            }
            var done = new java.util.concurrent.CompletableFuture<Void>();
            closing.onComplete(ignored -> done.complete(null));
            done.join();
        }
        if (closing.failed()) throw (IllegalStateException) closing.cause();
    }

    /**
     * Rejects new replication work and returns the same completion to all callers.
     * @return a future settled after accepted work stops and the persistence directory lock is released
     */
    public Future<Void> closeReplicationAsync() {
        List<AutoCloseable> resources = new ArrayList<>();
        synchronized (this) {
            if (replicationClosed) return replicationStopped.future();
            replicationClosed = true;
            resources.add(replicationQueue());
            resources.add(snapshots);
            for (CacheWrapper<?> wrapper : durableCaches.values())
                if (wrapper.primaryHandoff != null) resources.add(wrapper.primaryHandoff);
            for (CacheWrapper<?> wrapper : durableCaches.values())
                if (wrapper.durableStore != null) resources.add(wrapper.durableStore);
        }
        Future<Void> placementsStopped = partitionPlacements.closeAsync();
        // Queue completion invokes user handlers. Never hold the service monitor across callbacks.
        IllegalStateException failure = new IllegalStateException("Cannot close cache replication");
        for (AutoCloseable resource : resources) {
            try { resource.close(); }
            catch (Exception error) {
                failure.addSuppressed(error);
            }
        }
        placementsStopped.onComplete(placement -> {
            if (placement.failed()) failure.addSuppressed(placement.cause());
            try { if (persistence != null) persistence.close(); }
            catch (RuntimeException error) { failure.addSuppressed(error); }
            if (failure.getSuppressed().length == 0) replicationStopped.tryComplete();
            else replicationStopped.tryFail(failure);
        });
        return replicationStopped.future();
    }
	/** Whether this registry was constructed for clustered operation. */
	protected boolean clustered = false;
	private List<Handler<Cache< ?>>> onCacheCreated;

	/**
	 * How many times to retry waiting for a comm socket during startup cluster cache sync.
	 */
	private static final int STARTUP_SYNC_MAX_ATTEMPTS = 20;

	private static final long STARTUP_SYNC_RETRY_DELAY_MS = 250;

	/**
	 * Maximum delay between retries while waiting for com sockets.
	 */
	private static final long STARTUP_SYNC_MAX_RETRY_DELAY_MS = 5000;

	/**
	 * Creates a distributed cache registry backed by a cluster.
	 *
	 * @param cluster cluster providing the context, transport and membership
	 */
	public Caching(Cluster cluster) {
		this.setCluster(cluster);
		this.clustered = true;
		this.setContext(cluster.getContext());
		this.setCaches(new java.util.concurrent.ConcurrentHashMap<>());
		this.cacheMessageHandler = new CacheMessageHandlerImpl(this);
	}

	/**
	 * Creates a local cache registry without a cluster.
	 *
	 * @param context hosting runtime context
	 */
	public Caching(Context context) {
		setContext(context);
		this.setCaches(new java.util.concurrent.ConcurrentHashMap<>());
		this.cacheMessageHandler = new CacheMessageHandlerImpl(this);
	}

	private boolean isHttpDiscoveryServer(ClusterNode node) {
		try {
			if (node == null || node.getAttributes() == null) {
				return false;
			}
			Object v = node.getAttributes().get("isHttpDiscoveryServer");
			return v instanceof Boolean ? ((Boolean) v).booleanValue() : false;
		} catch (Exception ignore) {
			return false;
		}
	}

	/**
	 * Starts cache synchronization with the currently known remote data nodes. Discovery-only
	 * nodes are skipped. Call on a clustered registry after transport setup.
	 *
	 * @param handler receives the combined synchronization outcome
	 */
	public void synchronizeToCluster(Handler<AsyncResult<Void>> handler) {

		@SuppressWarnings("rawtypes")
		ArrayList<Future> nodes = new ArrayList<>();

		for (ClusterNode node : cluster.getRemoteNodes()) {
			// Discovery server is registry-only; not part of TCP mesh sync.
			if (isHttpDiscoveryServer(node)) {
				continue;
			}
			nodes.add(doSyncTpRemoteNode(node));
		}
		if (nodes.size() == 0) {
			handler.handle(Future.succeededFuture());
			return;
		}

        Futures.join(nodes.toArray(new Future[0])).onSuccess(ignored -> handler.handle(Future.succeededFuture()))
                .onFailure(error -> handler.handle(Future.failedFuture(error)));

	}

	private Future<ClusterNode> doSyncTpRemoteNode(ClusterNode node) {
		return Future.future(promise -> {
			try {
				if (node == null) {
					promise.tryFail(new NullPointerException("Target node is null"));
					return;
				}

				doSyncTpRemoteNodeWithRetry(node, 0, promise);
			} catch (Exception e) {
				promise.tryFail(e);
			}
		});
	}

	private void doSyncTpRemoteNodeWithRetry(ClusterNode node, int attempt,
			com.approok.core.async.Promise<ClusterNode> promise) {
		try {
			if (promise == null || promise.isComplated()) {
				return;
			}
			if (node == null) {
				promise.tryFail(new NullPointerException("Target node is null"));
				return;
			}

            ClusterNode member = cluster.getNodes().get(node.id());
            if (member == null) {
                promise.tryFail(new IllegalStateException("Cache sync target left the cluster: " + node.id()));
                return;
            }
            // Startup may race with mesh setup, but waiting must be bounded and use the current member.
            if (member.getComSocket() == null || !member.getComSocket().isActive()) {
                if (attempt >= STARTUP_SYNC_MAX_ATTEMPTS) {
                    promise.tryFail(new java.util.concurrent.TimeoutException("Cache sync socket did not become ready: " + node.id()));
                    return;
                }
				int nextAttempt = attempt + 1;
				long delay;
				if (attempt < STARTUP_SYNC_MAX_ATTEMPTS) {
					delay = STARTUP_SYNC_RETRY_DELAY_MS * (long) (attempt + 1);
				} else {
					delay = STARTUP_SYNC_MAX_RETRY_DELAY_MS;
				}
				delay = Math.min(delay, STARTUP_SYNC_MAX_RETRY_DELAY_MS);

				getContext().timer(t -> {
					// Important: node instance might be replaced in membership map; always re-fetch current.
					ClusterNode current = node;
					try {
						if (node.id() != null && cluster != null) {
							ClusterNode fromMap = cluster.getNodes().get(node.id());
							if (fromMap != null) {
								current = fromMap;
							}
						}
					} catch (Exception ignore) {
					}
					doSyncTpRemoteNodeWithRetry(current, nextAttempt, promise);
				}, delay);
				return;
			}

			TCPMessage message = new TCPMessage().setCode(TcpMessageCode.TCP_COM_CACHE_SYNC_REQUEST);
		
			cluster.getCommunicationSpi().send(member, message, hndlrSync -> {
                if (hndlrSync.succeeded()) {
                    promise.tryComplete(member);
				} else {
					promise.tryFail(hndlrSync.cause());
				}
			});
		} catch (Exception e) {
			promise.tryFail(e);
		}
	}

    private void reSyncNode(ClusterNode node) {
        replicationQueue().nodeReady(node.id(), false);
    }

	private final List<Handler<AsyncResult<Void>>> commSocketReadyWaiters = new ArrayList<>();

	/**
	 * Waits for currently known remote data nodes to have active communication sockets.
	 * The default deadline is 30 seconds, and a ready registry can complete inline.
	 *
	 * @param handler receives readiness or a timeout failure, or {@code null} to skip waiting
	 */
	public void waitForCommSocketsReady(Handler<AsyncResult<Void>> handler) {
		// Default timeout to avoid hanging startup forever.
		waitForCommSocketsReady(30000, handler);
	}

	/**
	 * Waits for known remote data nodes to have active communication sockets. A ready or local
	 * registry completes inline. Outstanding waiters share readiness and timeout notification.
	 *
	 * @param timeoutMs timeout in milliseconds, with a nonpositive value disabling this call's deadline
	 * @param handler receives readiness or timeout, or {@code null} to skip waiting
	 */
	public void waitForCommSocketsReady(long timeoutMs, Handler<AsyncResult<Void>> handler) {
		if (handler == null) {
			return;
		}
		if (!clustered || cluster == null) {
			handler.handle(Future.succeededFuture());
			return;
		}

		// If already ready, complete immediately.
		if (areMeshCommSocketsReady()) {
			handler.handle(Future.succeededFuture());
			return;
		}

		final long start = System.currentTimeMillis();

		// Otherwise, register and rely on topology events (join/reconnect/left) to trigger re-check.
		synchronized (commSocketReadyWaiters) {
			// Re-check under lock to avoid race with a topology event.
			if (areMeshCommSocketsReady()) {
				handler.handle(Future.succeededFuture());
				return;
			}
			commSocketReadyWaiters.add(handler);
		}

		// Periodic/time-bounded safety: keep re-checking and fail fast after timeout.
		try {
			scheduleCommSocketsReadyTimeoutCheck(start, timeoutMs);
		} catch (Exception ignore) {
		}

		// Next-tick recheck in case sockets were established without emitting an event.
		try {
			getContext().runOnContext(v -> notifyCommSocketsReadyIfNeeded());
		} catch (Exception ignore) {
		}
	}

	private void scheduleCommSocketsReadyTimeoutCheck(long start, long timeoutMs) {
		getContext().timer(t -> {
			// If ready, this will complete the waiters.
			notifyCommSocketsReadyIfNeeded();

			if (!areMeshCommSocketsReady()) {
				if (timeoutMs > 0 && System.currentTimeMillis() - start >= timeoutMs) {
					List<Handler<AsyncResult<Void>>> toFail;
					synchronized (commSocketReadyWaiters) {
						if (commSocketReadyWaiters.isEmpty()) {
							return;
						}
						toFail = new ArrayList<>(commSocketReadyWaiters);
						commSocketReadyWaiters.clear();
					}
					Exception ex = new IllegalStateException(
							"Comm socket mesh wasn't ready within " + timeoutMs + " ms");
					for (Handler<AsyncResult<Void>> h : toFail) {
						try {
							h.handle(Future.failedFuture(ex));
						} catch (Exception ignore) {
						}
					}
					return;
				}

				// Keep checking every 200ms while there are waiters.
				synchronized (commSocketReadyWaiters) {
					if (!commSocketReadyWaiters.isEmpty()) {
						scheduleCommSocketsReadyTimeoutCheck(start, timeoutMs);
					}
				}
			}
		}, 200);
	}

	private boolean areMeshCommSocketsReady() {
		try {
			if (!clustered || cluster == null) {
				return true;
			}
			List<ClusterNode> remoteNodes = cluster.getRemoteNodes();
			if (remoteNodes == null || remoteNodes.isEmpty()) {
				return true;
			}

			boolean allReady = true;
			StringBuilder notReady = null;

			for (ClusterNode n : remoteNodes) {
				if (n == null || isHttpDiscoveryServer(n)) {
					continue;
				}

				// Opportunistic fix: node object may be stale; use commClients if available.
				try {
					if (n.getComSocket() == null && cluster.getCommunicationSpi() != null
							&& cluster.getCommunicationSpi().getCommClients() != null) {
						var sock = cluster.getCommunicationSpi().getCommClients().get(n.id());
						if (sock instanceof com.approok.core.socket.tcp.TCPMessageSocket tcpSock) {
							n.setComSocket(tcpSock);
						}
					}
				} catch (Exception ignore) {
				}

				boolean ready = true;
				var s = n.getComSocket();
				if (s == null) {
					ready = false;
				} else {
					// Netty channel must be active for real readiness.
					try {
						ready = s.isActive();
					} catch (Exception e) {
						ready = false;
					}
				}

				if (!ready) {
					allReady = false;
					if (notReady == null) {
						notReady = new StringBuilder();
					}
					if (notReady.length() > 0) {
						notReady.append(" | ");
					}
					notReady.append("id=").append(n.id())
							.append(" name=").append(n.getName())
							.append(" comSocket=").append(n.getComSocket() != null ? "SET" : "NULL")
							.append(" active=").append(n.getComSocket() != null ? safeActive(n.getComSocket()) : "-");
				}
			}

			return allReady;
		} catch (Exception e) {
			return false;
		}
	}

	private String safeActive(com.approok.core.socket.tcp.TCPMessageSocket s) {
		try {
			return String.valueOf(s.isActive());
		} catch (Exception e) {
			return "false";
		}
	}

	private void notifyCommSocketsReadyIfNeeded() {
		synchronized (commSocketReadyWaiters) {
			if (commSocketReadyWaiters.isEmpty()) return;
		}
		if (!areMeshCommSocketsReady()) {
			return;
		}
		List<Handler<AsyncResult<Void>>> toComplete;
		synchronized (commSocketReadyWaiters) {
			if (commSocketReadyWaiters.isEmpty()) {
				return;
			}
			toComplete = new ArrayList<>(commSocketReadyWaiters);
			commSocketReadyWaiters.clear();
		}
		for (Handler<AsyncResult<Void>> h : toComplete) {
			try {
				h.handle(Future.succeededFuture());
			} catch (Exception ignore) {
			}
		}
	}

	private TopologyChangeHandler topologyChangeHandler = new TopologyChangeHandler() {

		@Override
		public Future<Void> topologyChanged(TopologyChangeEventType eventType, ClusterNode node) {
			if (eventType != TopologyChangeEventType.NODE_LEFT) attachKnownCommSocket(node);
            snapshots.ownerChanged(node.id(), node.getComSocket(), eventType == TopologyChangeEventType.NODE_LEFT);
			handoffMemberChanged(node, eventType == TopologyChangeEventType.NODE_LEFT);
			switch (eventType) {
			case NODE_JOINED:
				rebalanceCaches(node);
				break;
            case NODE_LEFT:
                replicationQueue().nodeUnavailable(node.id());
                changePrimaryNode(node);
				break;
			case NODE_RECONNECTED:
				reSyncNode(node);
				break;

			default:
				break;
			}

			// Event-driven barrier check: join/reconnect/left may change readiness.
			notifyCommSocketsReadyIfNeeded();
			return null;
		}

	};

    /** Membership broadcasts can arrive after the inbound socket was registered. Repair only this member. */
    private void attachKnownCommSocket(ClusterNode node) {
        if (node == null || node.id() == null || node.id().equals(getContext().id())
                || node.getComSocket() != null || cluster == null || cluster.getCommunicationSpi() == null) return;
        var known = cluster.getCommunicationSpi().getCommClients().get(node.id());
        if (known instanceof com.approok.core.socket.tcp.TCPMessageSocket socket && socket.isActive()) node.setComSocket(socket);
    }

	/**
	 * Re-evaluates ownership of caches whose primary node left.
	 *
	 * @param leftNode the former primary node
	 */
	private void changePrimaryNode(ClusterNode leftNode) {
        try {
            Comparator<ClusterNode> order = Comparator.comparingLong(ClusterNode::getJoinTime).thenComparing(ClusterNode::id);
            for (var entry : getCachesByPrimaryNode(leftNode.id()).entrySet()) {
                if (entry.getValue() instanceof CacheWrapper<?> wrapper && wrapper.primaryHandoff != null)
                    wrapper.primaryHandoff.observeOwner(leftNode);
                List<ClusterNode> candidates = getStoreNodes(entry.getValue(), true).stream()
                        .filter(member -> !member.id().equals(leftNode.id())).sorted(order).toList();
                ClusterNode selected = candidates.stream().filter(member -> order.compare(member, leftNode) > 0).findFirst()
                        .orElse(candidates.isEmpty() ? null : candidates.getFirst());
                if (selected != null && selected.id().equals(getContext().id())) {
                    entry.getValue().setPrimaryNodeId(selected.id());
                    entry.getValue().updatePrimaryNodeId(selected.id(), candidates.stream()
                            .filter(member -> !member.id().equals(getContext().id())).toList());
                }
            }
        } catch (Exception error) { getContext().logger().error(error); }
    }

	/**
	 * Create a {@link QueueCache}
	 * <p>
	 * The local node automatically set as the primary node for the cache
	 *
	 * @param <K>     Type of key
	 * @param <V>     Type of value
	 * @param <R>     Type of {@link Handler} result
	 * @param cache cache for this operation
	 * @param handler callback for the operation result
	 */
	public <K, V, R> void createCache(WiCache< V> cache, Handler<R> handler) {
        CacheConfig.requireLegacyPlacement(cache.getConfig());
        // The legacy callback has no failure parameter. Surface storage failures synchronously,
        // before asynchronous remote creation could otherwise swallow them and strand the caller.
        prepareDurableCache(cache);
		List<Future> remoteOps = new ArrayList<>();
		if (clustered && cache.getConfig().getCacheMode() != CacheMode.LOCAL) {
			for (ClusterNode node : getRemoteNodes(cache).stream().filter(p->!p.id().equals(getContext().id())).toList()) {
				remoteOps.add(createRemoteCache(node, cache));
			}
			Futures.join(remoteOps.toArray(new Future[0])).onComplete(hndr -> {
				addCache(cache);
				handler.handle((R) caches.get(cache.getName()));
			});
		} else {
			addCache(cache);
			handler.handle((R) caches.get(cache.getName()));
		}

	}

	/**
	 * Creates a remote cache using the supplied settings.
	 *
	 * @param node cluster node targeted by this operation
	 * @param cache cache for this operation
	 * @return future representing the operation outcome
	 */
	protected Future<Void> createRemoteCache(ClusterNode node, WiCache<?> cache) {

		return Future.future(promise -> {
			try {

				TCPMessage message = new TCPMessage(cache.toJsonObject().toBuffer())
						.setCode(TcpMessageCode.TCP_COM_CACHE_CREATE);

				getCluster().getCommunicationSpi().send(node, message, hndCrt -> {
					if (hndCrt.succeeded()) {
						promise.tryComplete();
					} else {
						promise.tryFail(hndCrt.cause());
						hndCrt.cause().printStackTrace();
					}
				});
			} catch (Exception e) {
				e.printStackTrace();
				promise.tryFail(e);
			}

		});

	}

	/**
	 * Registers a built cache and invokes cache creation listeners. Distributed caches may open durable state during registration.
	 *
	 * @param cache cache for this operation
	 */
	public void addCache(WiCache<?> cache) {
        CacheConfig.requireLegacyPlacement(cache.getConfig());
        synchronized (this) {
        checkLegacyName(cache.getName());
		if (cache instanceof CacheWrapper<?> wrapper && clustered && cache.getConfig().getCacheMode() != CacheMode.LOCAL) {
            if (getCaches().containsKey(cache.getName())) throw new IllegalStateException("Cache already registered: " + cache.getName());
            prepareDurableCache(cache);
            if (wrapper.durableStore != null) replicationQueue().register(wrapper);
        }
		getCaches().put(cache.getName(), cache);
        }
        if (cache instanceof CacheWrapper<?> wrapper && wrapper.primaryHandoff != null) wrapper.primaryHandoff.start();
		if (onCacheCreated != null) {
			for (Handler<Cache< ?>> handler : onCacheCreated) {
				handler.handle((Cache< ?>) cache);
			}
		}

	}

    private synchronized void prepareDurableCache(WiCache<?> cache) {
        if (!(cache instanceof CacheWrapper<?> wrapper) || !clustered || cache.getConfig().getCacheMode() == CacheMode.LOCAL) return;
        checkLegacyName(cache.getName());
        initializePersistence();
        if (persistence == null) return;
        CacheWrapper<?> existing = durableCaches.get(cache.getName());
        if (existing != null && existing != wrapper) throw new IllegalStateException("Cache already opening: " + cache.getName());
        if (wrapper.durableStore != null) return;
        wrapper.durableStore = persistence.open(wrapper, getContext().getAppRookConfig().getCacheJournalMaxBytes());
        try {
            wrapper.restoreDurableState(); wrapper.primaryHandoff = new CachePrimaryHandoff(wrapper);
            if (wrapper.initialLeadership != null) wrapper.primaryHandoff.accept(CachePrimaryHandoff.decode(wrapper.initialLeadership));
            durableCaches.put(cache.getName(), wrapper);
        }
        catch (RuntimeException error) {
            if (wrapper.primaryHandoff != null) wrapper.primaryHandoff.close();
            wrapper.durableStore.close(); wrapper.durableStore = null; throw error;
        }
    }

	/**
	 * Looks up a map cache by name. Use {@link #queueCache(String)} for a queue cache.
	 *
	 * @param <K> legacy key type parameter
	 * @param <V> expected value type
	 * @param cacheName registered cache name
	 * @return matching map cache, or {@code null} if absent
	 * @throws ClassCastException if the named cache is a different kind
	 */
	public <K, V> Cache< V> cache(String cacheName) {
		return (Cache< V>) getCaches().get(cacheName);
	}

	/**
	 * Looks up a queue cache by name.
	 *
	 * @param <K> legacy key type parameter
	 * @param <V> expected value type
	 * @param cacheName registered queue cache name
	 * @return matching queue cache, or {@code null} if absent
	 * @throws ClassCastException if the named cache is a different kind
	 */
	public <K, V> QueueCache< V> queueCache(String cacheName) {
		return (QueueCache< V>) getCaches().get(cacheName);
	}

	/**
	 * Uses the existing cache of the given name or creates one from the supplied settings.
	 * An existing cache keeps its configuration. For a newly created distributed cache,
	 * the callback runs after remote creation attempts settle.
	 * @param <V> expected value type
	 * @param config settings used to create a cache when absent
	 * @param handler receives the existing or newly registered cache
	 */
	public < V> void createOrGetCache(CacheConfig< V> config, Handler<Cache< V>> handler) {
        CacheConfig.requireLegacyPlacement(config);

		Cache< V> cache = (Cache< V>) getCaches().get(config.getName());
		if (cache == null) {

			cache = new Cache< V>(getCluster(), getContext());
			cache.setName(config.getName());
			cache.setLocalPrimaryNodeId(getContext().getId().toString());
			cache.config = config;

			createCache(cache, handler);
		} else {
			handler.handle(cache);
		}

	}

	/**
	 * Uses the existing cache or creates a cache with the default cache settings.
	 * @param <V> expected value type
	 * @param cacheName cache name
	 * @param handler receives the cache
	 */
	public < V> void createOrGetCache(String cacheName, Handler<Cache< V>> handler) {

		Cache< V> cache = (Cache< V>) getCaches().get(cacheName);
		if (cache == null) {
			CacheConfig< V> config = new CacheConfig< V>(cacheName);
			createOrGetCache(config, handler);
		} else {
			handler.handle(cache);
		}
	}

	/**
	 * Returns an existing named queue cache or creates it from the supplied configuration.
	 * The callback can run inline for an existing cache.
	 *
	 * @param <K> legacy key type parameter
	 * @param <V> type of queued values
	 * @param config settings to use if no cache is registered under this name
	 * @param handler receives the registered queue cache
	 */
	public <K, V> void createOrGetQueueCache(QueueCacheConfig< V> config, Handler<QueueCache< V>> handler) {
        CacheConfig.requireLegacyPlacement(config);

		QueueCache< V> cache = (QueueCache< V>) getCaches().get(config.getName());
		if (cache == null) {
			cache = new QueueCache< V>(getCluster(), getContext());
			cache.setName(config.getName());
			cache.setLocalPrimaryNodeId(getContext().getId().toString());
			cache.config = config;
			createCache(cache, handler);
		} else {
			handler.handle(cache);
		}
	}

	/**
	 * Returns an existing named queue cache or creates one with the specified capacity policy.
	 *
	 * @param <K> legacy key type parameter
	 * @param <V> type of queued values
	 * @param cacheName queue cache name
	 * @param mode policy applied when its capacity is reached
	 * @param maxSize maximum number of entries for a new queue cache
	 * @param handler receives the registered queue cache
	 */
	public <K, V> void createOrGetQueueCache(String cacheName, QueueCapacityMode mode, long maxSize,
			Handler<QueueCache< V>> handler) {
		QueueCache< V> cache = (QueueCache< V>) getCaches().get(cacheName);
		if (cache == null) {
			cache = new QueueCache< V>(getCluster(), getContext());
			QueueCacheConfig< V> config = new QueueCacheConfig<>(cacheName);
			config.setQueueSizeMode(mode);
			config.setMaxSize(maxSize);
			config.setName(cacheName);
			cache.setName(cacheName);
			cache.setPrimaryNodeId(getContext().getId().toString());
			cache.config = config;
			createCache(cache, handler);
		} else {
			handler.handle(cache);
		}
	}

	/**
	 * Looks up a registered cache by name.
	 * @param <V> expected value type
	 * @param cacheName name to look up
	 * @return matching cache, or null if absent
	 */
	public <V> WiCache< V> getCache(String cacheName) {
		return (WiCache<V>) getCaches().get(cacheName);
	}

	/**
	 * Looks up a named cache through a caller-selected type. Use the actual registered cache type.
	 *
	 * @param <V> expected value type
	 * @param <T> expected cache type
	 * @param cacheName registered cache name
	 * @return matching cache, or {@code null} if absent
	 */
	public < V, T> T getWiCache(String cacheName) {
		return (T) getCaches().get(cacheName);
	}

	/**
	 * Uses a configuration's name to retrieve an existing cache.
	 *
	 * @param <V> expected value type
	 * @param <T> expected cache type
	 * @param cacheConfig configuration supplying the name
	 * @return matching cache, or {@code null} if absent
	 */
	public < V, T> T getCache(WiCacheConfig<V> cacheConfig) {
		return (T) getCaches().get(cacheConfig.getName());
	}

	/**
	 * Removes a registered cache from this node, disposes replication for it and clears local
	 * entries. Look up the cache first if the name may be unregistered.
	 *
	 * @param cacheName existing cache to dispose
	 * @throws Exception if clearing or disposal fails
	 */
	public void disposeCache(String cacheName) throws Exception {
		try {
			WiCache<?> cache = getCache(cacheName);
            if (cache instanceof CacheWrapper<?> wrapper) {
                if (wrapper.primaryHandoff != null) wrapper.primaryHandoff.close();
                replicationQueue().dispose(wrapper);
                synchronized (this) { durableCaches.remove(cacheName, wrapper); }
            }
            cache.clearLocal();
            caches.remove(cacheName);
		} catch (Exception e) {
			throw e;
		}

	}

	/**
	 * Rebalances distributed caches after the supplied node leaves the cluster.
	 *
	 * @param clusterNode cluster node for this operation
	 */
	public void rebalanceCaches(ClusterNode clusterNode) {

		if (!clusterNode.id().toString().equals(getContext().getId())) {

			List<Entry<String, WiCache<?>>> primaryCaches = getPrimaryCaches();

			for (Entry<String, WiCache<?>> cache : primaryCaches) {

				// Check cache group / store group based on cacheMode
				if (getRemoteNodes(cache.getValue()).contains(clusterNode)) {

                    CacheWrapper<?> wrapper = (CacheWrapper<?>) cache.getValue();
                    replicationQueue().pause(wrapper, clusterNode.id(), true);
                    if (replicationClosed || wrapper.replicationDisposed) continue;
                    Futures.join(createRemoteCache(clusterNode, cache.getValue())).onSuccess(hndlrSuc -> {
                        replicationQueue().pause(wrapper, clusterNode.id(), false);
                        if (replicationClosed || wrapper.replicationDisposed) return;
                        replicationQueue().nodeReady(clusterNode.id(), false);
						wrapper.replaceSnapshotToRemote(clusterNode, handlerPutRemote -> {

                            if (handlerPutRemote.failed()) getContext().logger().error(handlerPutRemote.cause());
                            else getContext().logger().info(cache.getValue().getName() + " -> Synchronized on " + clusterNode);
						});
                    }).onFailure(hndlrFl -> {
                        replicationQueue().pause(wrapper, clusterNode.id(), false);
                        getContext().logger().info("An error occoured when creating remote Cache Remote Node -> "
								+ clusterNode.toString() + " Cache -> " + cache.getValue().getName());
					});

				}
			}
		}

	}

	/**
	 * Collects non-local caches that currently name the supplied node as primary.
	 *
	 * @param primaryNodeId non-null primary node identifier
	 * @return name-to-cache mapping collected from the current registry
	 */
	public Map<String, WiCache<?>> getCachesByPrimaryNode(String primaryNodeId) {

		return getCaches().entrySet().stream()
				.filter(p -> p.getValue().getConfig().getCacheMode() != CacheMode.LOCAL
						&& p.getValue().getPrimaryNodeId().equals(primaryNodeId.toString()))
				.collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
	}

	/**
	 * Finds distributed caches whose current primary node is this context.
	 *
	 * @return entries selected from the current registry
	 */
	public List<Entry<String, WiCache<?>>> getPrimaryCaches() {

		return getCaches().entrySet().stream().filter(p -> p.getValue().getConfig().getCacheMode() != CacheMode.LOCAL
				&& p.getValue().getPrimaryNodeId().equals(getContext().getId())).collect(Collectors.toList());
	}

	/**
	 * Finds remote nodes eligible to store the cache according to its mode and group configuration.
	 *
	 * @param cache cache whose storage membership is requested
	 * @return matching remote nodes, or an empty list for a local cache
	 */
	public List<ClusterNode> getRemoteNodes(WiCache<?> cache) {
		// Remote nodes that should actually host/store this cache.
		// For REPLICATED cache, store nodes are derived from cacheGroup.
		// For PARTITIONED cache, store nodes are derived from storeGroup.
		return getStoreNodes(cache, false);
	}

	/**
	 * Finds nodes matching the cache group. To find storage nodes for a partitioned cache, use
	 * {@link #getStoreNodes(WiCache, boolean)}.
	 *
	 * @param cache cache supplying the group filter
	 * @param withLocal whether to include a matching local node
	 * @return nodes in the requested group
	 */
	public List<ClusterNode> getNodesByCache(WiCache<?> cache,boolean withLocal) {
 		return getNodesByGroup(cache.getCacheGroup(),withLocal);
 	}

	/**
	 * Filters current cluster membership by the group constraints.
	 *
	 * @param group group filter, or {@code null} to accept every node
	 * @param withLocal whether to include a matching local node
	 * @return matching cluster nodes
	 */
	public List<ClusterNode> getNodesByGroup(CacheGroup group,boolean withLocal) {
		return cluster.getAllNodes().stream()
                .filter(node -> withLocal || !java.util.Objects.equals(context.id(), node.id()))
                .filter(node -> matchesGroup(group, node)).collect(Collectors.toList());
	}

	/**
	 * Checks whether this context qualifies to store entries for the cache.
	 *
	 * @param cache cache to evaluate
	 * @return whether the local node is eligible
	 */
	public boolean isStoreNode(WiCache<?> cache) {
		return isStoreNode(cache, getContext());
	}

    /**
     * Checks storage eligibility for a particular node. Replicated caches use their cache group,
     * partitioned caches use their store group, and local caches qualify only on the local node.
     *
     * @param cache cache with the storage configuration to evaluate
     * @param node candidate node, or {@code null} to return false
     * @return whether the node is eligible to store entries
     */
    public boolean isStoreNode(WiCache<?> cache, ClusterNode node) {
        if (node == null) return false;
        if (cache.getConfig().getCacheMode() == CacheMode.LOCAL)
            return java.util.Objects.equals(getContext().id(), node.id());
        return matchesGroup(storeGroup(cache), node);
    }

    private static CacheGroup storeGroup(WiCache<?> cache) {
        AppRookCacheConfig<?> config = cache.getConfig();
        return config.getCacheMode() == CacheMode.REPLICATED ? config.getCacheGroup() : config.getStoreGroup();
    }

    private static boolean matchesGroup(CacheGroup group, ClusterNode node) {
        if (group == null) return true;
        return (group.getNodeName() == null || group.getNodeName().equals(node.getName()))
                && (group.getNodeType() == null || group.getNodeType() == node.nodeType())
                && (group.getAttName() == null || (node.getAttributes() != null
                    && node.getAttributes().containsKey(group.getAttName())
                    && java.util.Objects.equals(group.getAttValue(), node.getAttributes().get(group.getAttName()))));
    }


	/**
	 * Sends a disposal request to a remote cache node.
	 *
	 * @param targetNode cluster node targeted by this operation
	 * @param cacheMessage message identifying the cache to dispose
	 * @param handler callback that receives the completion outcome
	 */
	public void disposeCache(ClusterNode targetNode, CacheMessage< ?> cacheMessage,
			Handler<AsyncResult<Void>> handler) {

		cacheMessage.setCode(TcpMessageCode.TCP_COM_CACHE_DISPOSE).setSocket(targetNode.getComSocket());

		getCluster().getCommunicationSpi().send(targetNode, cacheMessage, handlerSend -> {
			if (handlerSend.succeeded()) {
				handler.handle(Future.succeededFuture());
			} else {
				handler.handle(Future.failedFuture(handlerSend.cause()));
			}
		});

	}

	/**
	 * Sends a primary-node update to a remote cache node.
	 *
	 * @param targetNode cluster node targeted by this operation
	 * @param cacheMessage message carrying the cache and new primary identifier
	 * @param handler callback that receives the buffer result or a reported failure
	 */
	public void setCachePrimaryNodeId(ClusterNode targetNode, CacheMessage< ?> cacheMessage,
			Handler<AsyncResult<Buffer>> handler) {

		cacheMessage.setCode(TcpMessageCode.TCP_COM_CACHE_SET_PNID).setSocket(targetNode.getComSocket());

		getCluster().getCommunicationSpi().send(targetNode, cacheMessage, handlerSend -> {
			if (handlerSend.succeeded()) {
				handler.handle(Future.succeededFuture());
			} else {
				handler.handle(Future.failedFuture(handlerSend.cause()));
			}
		});

	}
	
	/**
	 * Selects nodes that may store this cache given its mode and group settings.
	 *
	 * @param cache cache to evaluate
	 * @param widthLocal whether to include the local node when eligible
	 * @return eligible nodes from current membership
	 */
	public List<ClusterNode> getStoreNodes(WiCache<?> cache,boolean widthLocal) {
		if (cache.getConfig().getCacheMode() == CacheMode.LOCAL)
            return widthLocal ? List.of(getContext()) : List.of();
        return getNodesByGroup(storeGroup(cache), widthLocal);
	}

	/**
	 * Returns the cluster serving this registry.
	 *
	 * @return assigned cluster, or {@code null} for a local registry
	 */
	public Cluster getCluster() {
		return cluster;
	}

	/**
	 * Sets the cluster.
	 *
	 * @param cluster new cluster
	 */
	public void setCluster(Cluster cluster) {
		this.cluster = cluster;
	}

	/**
	 * Returns the live cache registry. Register caches through creation methods so registration
	 * also runs persistence and notification hooks.
	 *
	 * @return live name-to-cache mapping
	 */
	public Map<String, WiCache< ?>> getCaches() {
		return caches;
	}

	/**
	 * Sets the caches.
	 *
	 * @param caches new caches
	 */
	public void setCaches(Map<String, WiCache<?>> caches) {
        this.caches = new java.util.concurrent.ConcurrentHashMap<>(caches);
	}

	/** {@return the topology change handler} */
	public TopologyChangeHandler getTopologyChangeHandler() {
		return topologyChangeHandler;
	}

	/**
	 * Returns the runtime context hosting cache operations.
	 *
	 * @return configured context
	 */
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

	/** {@return the cache message handler} */
	public CacheMessageHandler getCacheMessageHandler() {
		return cacheMessageHandler;
	}

	/**
	 * Removes a previously registered cache creation callback.
	 *
	 * @param event callback to remove
	 */
	public void removeCacheCreateListener(Handler<Cache< ?>> event) {
		if (onCacheCreated != null) {
			onCacheCreated.remove(event);
		}
	}

	/**
	 * Registers a callback to run after new caches are added.
	 *
	 * @param event callback invoked with the newly registered cache
	 */
	public void addCacheCreateListener(Handler<Cache< ?>> event) {
		if (onCacheCreated == null) {
			onCacheCreated = new ArrayList<Handler<Cache< ?>>>();
		}
		onCacheCreated.add(event);
	}

	/** {@return the on cache created} */
	public List<Handler<Cache<?>>> getCacheCreateListeners() {
		return onCacheCreated;

	}

}
