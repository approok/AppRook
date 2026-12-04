package com.approok.core.socket.tcp;

import java.net.InetSocketAddress;
import java.net.UnixDomainSocketAddress;
import java.util.UUID;
import java.util.concurrent.atomic.LongAdder;

import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.tcp.TCPServerDiagnostics.Address;
import com.approok.core.socket.tcp.TCPServerDiagnostics.ListenerSample;
import com.approok.core.utils.RollingMinuteCounter;

/** Measurements of a single TCP bind attempt and its child connections. */
final class TCPListenerMetrics {
	private final String id = UUID.randomUUID().toString();
	private final TCPServer.Kind kind;
	private final boolean tls;
	private final Address configuredAddress;
	private final RollingMinuteCounter opens = new RollingMinuteCounter();
	private final RollingMinuteCounter closes = new RollingMinuteCounter();
	private Address boundAddress;
	private String state = "binding";
	private Long startedAt;
	private Long endedAt;
	private long opened;
	private long closed;
	private long bindErrors;
	final LongAdder bytesRead = new LongAdder();
	final LongAdder bytesWritten = new LongAdder();
	final LongAdder tlsHandshakeErrors = new LongAdder();
	final LongAdder channelErrors = new LongAdder();
	final LongAdder messageErrors = new LongAdder();
	final LongAdder writeErrors = new LongAdder();

	TCPListenerMetrics(TCPServer.Kind kind, boolean tls, SocketAddress address, AbstractTCPServerConfig config) {
		this.kind = kind;
		this.tls = tls;
		configuredAddress = address == null ? new Address(config.getHost(), config.getPort(), null)
				: address.isDomainSocket() ? new Address(null, null, address.path()) : new Address(address.host(), address.port(), null);
	}

	String id() {
		return id;
	}

	synchronized void bound(java.net.SocketAddress address) {
		if (address instanceof InetSocketAddress inet) {
			boundAddress = new Address(inet.getHostString(), inet.getPort(), null);
		} else if (address instanceof UnixDomainSocketAddress unix) {
			boundAddress = new Address(null, null, unix.getPath().toString());
		}
		startedAt = System.currentTimeMillis();
		if ("binding".equals(state)) state = "listening";
	}

	synchronized void stopping() {
		if (endedAt == null) state = "stopping";
	}

	synchronized void end(boolean bindFailed) {
		if (endedAt != null) return;
		state = bindFailed ? "failed" : "stopped";
		if (bindFailed) bindErrors++;
		endedAt = System.currentTimeMillis();
	}

	synchronized void opened() {
		opened++;
		opens.increment(System.nanoTime());
	}

	synchronized void closed() {
		closed++;
		closes.increment(System.nanoTime());
	}

	synchronized ListenerSample snapshot() {
		long now = System.nanoTime();
		return new ListenerSample(id, kind, state, tls, configuredAddress, boundAddress, startedAt, endedAt,
				opened - closed, opened, closed, opens.count(now), closes.count(now), bytesRead.sum(), bytesWritten.sum(),
				bindErrors, tlsHandshakeErrors.sum(), channelErrors.sum(), messageErrors.sum(), writeErrors.sum());
	}
}
