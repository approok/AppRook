package com.approok.core.socket.tcp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import com.approok.core.utils.RollingMinuteCounter;

/** Per-runtime registry of TCP listeners and a bounded history of terminal bind attempts. */
public final class TCPServerDiagnostics {
	/** Number of seconds used for open and close rates. */
	public static final int RATE_WINDOW_SECONDS = RollingMinuteCounter.WINDOW_SECONDS;
	private static final int COMPLETED_LIMIT = 64;

	private final Map<String, TCPListenerMetrics> listeners = new LinkedHashMap<>();
	private final LinkedHashSet<String> completed = new LinkedHashSet<>();

	/** Creates an empty listener registry. */
	public TCPServerDiagnostics() {}

	/**
	 * Returns the internal EventBus topic used to request one node's report.
	 *
	 * @param nodeId the node identifier
	 * @return the node's TCP listener diagnostics topic
	 */
	public static String topic(String nodeId) {
		return nodeId + "-tcp-inspection";
	}

	synchronized void register(TCPListenerMetrics listener) {
		listeners.put(listener.id(), listener);
	}

	synchronized void complete(TCPListenerMetrics listener) {
		if (listeners.get(listener.id()) != listener) return;
		completed.add(listener.id());
		if (completed.size() > COMPLETED_LIMIT) {
			listeners.remove(completed.removeFirst());
		}
	}

	/**
	 * Returns all observed listeners, or a single listener when its instance ID is supplied.
	 *
	 * @param nodeId the node identifier
	 * @param listenerId the identifier used to match a specific listener
	 * @return the node's matching TCP listener snapshots
	 */
	public NodeSample sample(String nodeId, String listenerId) {
		long observedAt = System.currentTimeMillis();
		List<TCPListenerMetrics> selected;
		synchronized (this) {
			selected = listenerId == null ? new ArrayList<>(listeners.values()) : Stream.ofNullable(listeners.get(listenerId)).toList();
		}
		return new NodeSample(nodeId, observedAt, selected.stream().map(TCPListenerMetrics::snapshot).toList());
	}

	/**
	 * Listener records and a timestamp in Unix epoch milliseconds.
	 *
	 * @param nodeId the node identifier
	 * @param observedAt the observation time in epoch milliseconds
	 * @param listeners the configured listeners
	 */
	public record NodeSample(String nodeId, long observedAt, List<ListenerSample> listeners) {}

	/**
	 * A transport bind address. Domain socket addresses use the path field.
	 *
	 * @param host the hostname or IP address
	 * @param port the TCP port
	 * @param path the route path
	 */
	public record Address(String host, Integer port, String path) {}

	/**
	 * One bind attempt and the measurements of its accepted connections.
	 *
	 * @param listenerId the identifier used to match a specific listener
	 * @param kind the category of resource or operation
	 * @param state the reported state
	 * @param tls the TLS settings or flag for the connection
	 * @param configuredAddress the configured listener address, before binding
	 * @param boundAddress the address the listener bound to, when available
	 * @param startedAt the recorded start time
	 * @param endedAt the recorded end time
	 * @param activeConnections the number of connections currently open
	 * @param openedConnections the number of opened connections
	 * @param closedConnections the number of closed connections
	 * @param opensInWindow the number of connections opened during the window
	 * @param closesInWindow the number of connections closed during the window
	 * @param bytesRead the number of bytes read
	 * @param bytesWritten the number of bytes written
	 * @param bindErrors the number of listener bind failures
	 * @param tlsHandshakeErrors the number of failed TLS handshakes
	 * @param channelErrors the number of channel errors
	 * @param messageErrors the number of message handling errors
	 * @param writeErrors the number of recorded write errors
	 */
	public record ListenerSample(String listenerId, TCPServer.Kind kind, String state, boolean tls,
			Address configuredAddress, Address boundAddress, Long startedAt, Long endedAt,
			long activeConnections, long openedConnections, long closedConnections, long opensInWindow, long closesInWindow,
			long bytesRead, long bytesWritten, long bindErrors, long tlsHandshakeErrors, long channelErrors,
			long messageErrors, long writeErrors) {}
}
