package com.approok.core.socket.http;

import java.net.InetSocketAddress;
import java.net.UnixDomainSocketAddress;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Supplier;

import com.approok.core.socket.SocketAddress;
import com.approok.core.traffic.PerformanceTrendCounters;
import com.approok.core.traffic.PerformanceTrendCounters.Protocol;
import com.approok.core.traffic.HistoryIdentity;
import com.approok.core.traffic.ResourcePerformanceCounters.Registration;
import com.approok.core.utils.RollingMinuteCounter;
import io.netty.channel.Channel;

/** Runtime inventory of inbound HTTP listeners, including a bounded history of ended bind attempts. */
public final class HttpServerDiagnostics {
	/**
	 * The length of the rolling request-rate window in seconds.
	 */
	public static final int RATE_WINDOW_SECONDS = RollingMinuteCounter.WINDOW_SECONDS;
	private static final int HISTORY_LIMIT = 64;

	private final Map<String, Listener> listeners = new LinkedHashMap<>();
	private final LinkedHashSet<String> ended = new LinkedHashSet<>();
	private final Supplier<PerformanceTrendCounters> performance;

	/**
	 * Starts a live HTTP listener registry without a source for performance history.
	 */
	public HttpServerDiagnostics() { this(() -> null); }
	/**
	 * Starts a live HTTP listener registry with access to performance history.
	 *
	 * @param performance supplies the current performance counters, or {@code null} from the supplier
	 *     when unavailable
	 */
	public HttpServerDiagnostics(Supplier<PerformanceTrendCounters> performance) { this.performance = performance; }

	/**
	 * Identifies the role of an HTTP listener.
	 */
	public enum Kind {
		/**
		 * A listener for application routes.
		 */
		APPLICATION,
		/**
		 * A listener that accepts gateway requests.
		 */
		GATEWAY,
		/**
		 * A listener for HTTP cluster discovery.
		 */
		CLUSTER_DISCOVERY
	}

	/**
	 * Returns the internal EventBus topic for a node's report.
	 *
	 * @param nodeId the node identifier
	 * @return the HTTP diagnostics topic for the given node
	 */
	public static String topic(String nodeId) {
		return nodeId + "-http-inspection";
	}

	/**
	 * Starts recording a listener bind attempt.
	 *
	 * @param kind the category of resource or operation
	 * @param tls the TLS settings or flag for the connection
	 * @param rootPath the path under which the listener serves requests
	 * @param address the address to inspect
	 * @param host the hostname or IP address
	 * @param port the TCP port
	 * @return the listener registration to update as requests and lifecycle events occur
	 */
	public synchronized Listener register(Kind kind, boolean tls, String rootPath, SocketAddress address,
			String host, int port) {
		Address configured = address == null ? new Address(host, port, null) : address.isDomainSocket()
				? new Address(null, null, address.path()) : new Address(address.host(), address.port(), null);
		var capture = kind == Kind.CLUSTER_DISCOVERY ? null : performance.get();
		var listener = new Listener(kind, tls, rootPath, configured, capture != null && capture.settings().httpEnabled() ? capture : null);
		listeners.put(listener.id, listener);
		return listener;
	}

	private synchronized void retainEnded(Listener listener) {
		ended.add(listener.id);
		if (ended.size() > HISTORY_LIMIT) listeners.remove(ended.removeFirst());
	}

	/**
	 * Samples all listeners or the selected listener instance.
	 *
	 * @param nodeId the node identifier
	 * @param listenerId the identifier used to match a specific listener
	 * @return the selected listener diagnostics for the node
	 */
	public NodeSample sample(String nodeId, String listenerId) {
		long observedAt = System.currentTimeMillis();
		List<Listener> selected;
		synchronized (this) {
			var listener = listeners.get(listenerId);
			selected = listenerId == null ? new ArrayList<>(listeners.values()) : listener == null ? List.of() : List.of(listener);
		}
		return new NodeSample(nodeId, observedAt, selected.stream().map(Listener::snapshot).toList());
	}

	/**
	 * Listener identity and counters from one runtime.
	 *
	 * @param nodeId the node identifier
	 * @param observedAt the observation time in epoch milliseconds
	 * @param listeners the configured listeners
	 */
	public record NodeSample(String nodeId, long observedAt, List<ListenerSample> listeners) {}

	/**
	 * Configured or bound address.
	 *
	 * @param host the hostname or IP address
	 * @param port the TCP port
	 * @param path the route path
	 */
	public record Address(String host, Integer port, String path) {}

	/**
	 * A listener and its request measurements.
	 *
	 * @param listenerId the identifier used to match a specific listener
	 * @param kind the category of resource or operation
	 * @param state the reported state
	 * @param tls the TLS settings or flag for the connection
	 * @param rootPath the path under which the listener serves requests
	 * @param configuredAddress the configured listener address, before binding
	 * @param boundAddress the address the listener bound to, when available
	 * @param startedAt the recorded start time
	 * @param endedAt the recorded end time
	 * @param bindErrors the number of listener bind failures
	 * @param requests the number of requests
	 * @param requestsInWindow the number of requests counted during the window
	 * @param completedRequests the number of requests with a completed response
	 * @param abortedRequests requests that ended before a response was completed
	 * @param clientErrorResponses the number of client-error responses
	 * @param serverErrorResponses the number of server-error responses
	 * @param statusCodes the response counts grouped by status code
	 * @param responseNanos the accumulated response time in nanoseconds
	 * @param maxResponseNanos the longest recorded response time in nanoseconds
	 */
	public record ListenerSample(String listenerId, Kind kind, String state, boolean tls, String rootPath,
			Address configuredAddress, Address boundAddress, Long startedAt, Long endedAt, long bindErrors,
			long requests, long requestsInWindow, long completedRequests, long abortedRequests, long clientErrorResponses,
			long serverErrorResponses, Map<Integer, Long> statusCodes, long responseNanos, long maxResponseNanos) {}

	/** Updates the metrics for one bind attempt. */
	public final class Listener {
		private final String id = UUID.randomUUID().toString();
		private final Kind kind;
		private final boolean tls;
		private final String rootPath;
		private final Address configuredAddress;
		private final PerformanceTrendCounters history;
		private Registration resourceHistory;
		private final RollingMinuteCounter requestWindow = new RollingMinuteCounter();
		private final Map<Integer, Long> statusCodes = new TreeMap<>();
		private String state = "binding";
		private Address boundAddress;
		private Long startedAt;
		private Long endedAt;
		private long bindErrors;
		private long requests;
		private long completedRequests;
		private long abortedRequests;
		private long clientErrorResponses;
		private long serverErrorResponses;
		private long responseNanos;
		private long maxResponseNanos;

		private Listener(Kind kind, boolean tls, String rootPath, Address configuredAddress, PerformanceTrendCounters history) {
			this.kind = kind;
			this.tls = tls;
			this.rootPath = rootPath;
			this.configuredAddress = configuredAddress;
			this.history = history;
		}

		/**
		 * Records the actual bind address and observes the parent channel's close.
		 *
		 * @param channel the channel handling the operation
		 */
		public void bound(Channel channel) {
			synchronized (this) {
				if (channel.localAddress() instanceof InetSocketAddress inet) {
					boundAddress = new Address(inet.getHostString(), inet.getPort(), null);
				} else if (channel.localAddress() instanceof UnixDomainSocketAddress unix) {
					boundAddress = new Address(null, null, unix.getPath().toString());
				}
				startedAt = System.currentTimeMillis();
				if ("binding".equals(state)) {
					state = "listening";
					if (history != null && history.resources() != null) {
						resourceHistory = history.resources().registerHttp(id, HistoryIdentity.listener("http", kind.name(), tls,
								rootPath, configuredAddress.host(), configuredAddress.port(), configuredAddress.path()));
					}
				}
			}
			channel.closeFuture().addListener(ignored -> end(false));
		}

		/** Marks a requested listener shutdown. */
		public synchronized void stopping() {
			if (endedAt == null) state = "stopping";
		}

		/** Marks an unsuccessful bind attempt. */
		public void failed() {
			end(true);
		}

		private void end(boolean failed) {
			synchronized (this) {
				if (endedAt != null) return;
				state = failed ? "failed" : "stopped";
				if (failed) bindErrors++;
				endedAt = System.currentTimeMillis();
				if (resourceHistory != null) resourceHistory.close();
			}
			retainEnded(this);
		}

		/**
		 * Counts a decoded request and returns the monotonic start time for response timing.
		 *
		 * @return the monotonic start reading for timing the request
		 */
		public synchronized long requestStarted() {
			long now = System.nanoTime();
			requestWindow.increment(now);
			requests++;
			return now;
		}

		/**
		 * Records a written terminal response.
		 *
		 * @param status the status of the operation
		 * @param requestStarted the recorded start time for the request
		 */
		public synchronized void responseCompleted(int status, long requestStarted) {
			completedRequests++;
			if (status >= 100 && status <= 999) statusCodes.merge(status, 1L, Long::sum);
			if (status >= 400 && status < 500) clientErrorResponses++;
			if (status >= 500 && status < 600) serverErrorResponses++;
			long duration = System.nanoTime() - requestStarted;
			responseNanos += duration;
			maxResponseNanos = Math.max(maxResponseNanos, duration);
			if (history != null) history.record(Protocol.HTTP, status >= 500 && status < 600, duration);
			if (resourceHistory != null) resourceHistory.record(status >= 500 && status < 600, duration);
		}

		/** Records a request that ended before its terminal response was written. */
		public synchronized void requestAborted() {
			abortedRequests++;
			if (resourceHistory != null) resourceHistory.abort();
		}

		private synchronized ListenerSample snapshot() {
			return new ListenerSample(id, kind, state, tls, rootPath, configuredAddress, boundAddress,
					startedAt, endedAt, bindErrors, requests, requestWindow.count(System.nanoTime()),
					completedRequests, abortedRequests, clientErrorResponses, serverErrorResponses,
					new TreeMap<>(statusCodes), responseNanos, maxResponseNanos);
		}
	}
}
