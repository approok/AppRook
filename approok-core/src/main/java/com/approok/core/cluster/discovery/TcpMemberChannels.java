package com.approok.core.cluster.discovery;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.net.ssl.SSLPeerUnverifiedException;

import com.approok.core.async.Future;
import com.approok.core.async.Promise;
import com.approok.core.cluster.Cluster;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.socket.tcp.TCPMessageSocket;

import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;

/** Associates authenticated Discovery sessions with the Node channels they admit. */
final class TcpMemberChannels {
	@FunctionalInterface
	interface JoinConfirmation {
		ChannelFuture write() throws Exception;
	}

	static final class Admission {
		final String identity;
		TCPMessageSocket discovery;
		String nodeId;
		String incomingNodeId;
		TCPMessageSocket incoming;
		boolean incomingReady;
		TCPMessageSocket pendingOutgoing;
		ClusterNode member;

		private Admission(String identity, TCPMessageSocket discovery, String nodeId) {
			this.identity = identity;
			this.discovery = discovery;
			this.nodeId = nodeId;
		}
	}

	private final Cluster cluster;
	private final Map<String, Admission> admissions = new HashMap<>();
	private boolean stopped;

	TcpMemberChannels(Cluster cluster) {
		this.cluster = cluster;
	}

	synchronized ClusterNode member(String identity) {
		var entry = admissions.get(identity);
		if (stopped || entry == null || entry.member == null || cluster.getNodes().get(entry.nodeId) != entry.member) {
			return null;
		}
		return entry.member;
	}

	synchronized Admission expect(String identity, TCPMessageSocket discovery, String nodeId)
			throws SSLPeerUnverifiedException {
		if (stopped || !discovery.isActive()) throw new SSLPeerUnverifiedException("TCP Discovery session is closed");
		var entry = admissions.get(identity);
		if (entry == null) {
			entry = new Admission(identity, discovery, nodeId);
			admissions.put(identity, entry);
			var pending = entry;
			discovery.closeFuture().addListener(ignored -> abort(pending));
		} else {
			if (entry.discovery != discovery || entry.member != null || !matches(entry, nodeId)) {
				throw new SSLPeerUnverifiedException("TCP member identity already has a Discovery admission");
			}
			if (nodeId != null) entry.nodeId = nodeId;
		}
		return entry;
	}

	synchronized boolean acceptIncoming(String identity, String nodeId, TCPMessageSocket socket) {
		var entry = admissions.get(identity);
		if (stopped || nodeId == null || nodeId.isBlank() || entry == null || !entry.discovery.isActive()
				|| !matches(entry, nodeId) || entry.incoming != null && entry.incoming.isActive()
				|| entry.member != null && cluster.getNodes().get(nodeId) != entry.member) {
			return false;
		}
		entry.incomingNodeId = nodeId;
		entry.incoming = socket;
		entry.incomingReady = false;
		socket.observeClusterPeer(nodeId);
		socket.handler(message -> {
			if (isCurrent(entry, socket)) cluster.getCommunicationSpi().getMessageReceiveHandler().handle(message);
			else socket.close();
		});
		socket.closeFuture().addListener(ignored -> removeIncoming(entry, socket));
		if (entry.member == null) socket.config().setAutoRead(false);
		// The setup handler writes its acknowledgement before returning to this event loop.
		socket.eventLoop().execute(() -> incomingReady(entry, socket));
		return true;
	}

	Future<Void> confirm(Admission entry, ClusterNode member, TCPMessageSocket outgoing, JoinConfirmation confirmation) {
		if (!prepare(entry, outgoing)) {
			outgoing.close();
			return Future.failedFuture("TCP member admission changed before confirmation");
		}
		var discovery = entry.discovery;
		var barrier = Promise.<Void>promise();
		var completed = Promise.<Void>promise();
		ChannelFutureListener closed = ignored -> barrier.tryFail(new IOException("TCP join closed before confirmation"));
		discovery.closeFuture().addListener(closed);
		outgoing.closeFuture().addListener(closed);
		barrier.onComplete(result -> {
			discovery.closeFuture().removeListener(closed);
			outgoing.closeFuture().removeListener(closed);
			if (result.succeeded() && publish(entry, member, outgoing)) {
				completed.tryComplete();
			} else {
				abort(entry);
				if (result.failed()) completed.tryFail(result.cause());
				else completed.tryFail("TCP member admission changed during confirmation");
			}
		});
		try {
			if (confirmation == null) barrier.tryComplete();
			else if (!barrier.isComplated()) confirmation.write().addListener(written -> {
				if (written.isSuccess()) barrier.tryComplete();
				else barrier.tryFail(written.cause());
			});
		} catch (Exception failure) {
			barrier.tryFail(failure);
		}
		return completed.future();
	}

	private synchronized boolean prepare(Admission entry, TCPMessageSocket outgoing) {
		if (stopped || admissions.get(entry.identity) != entry || entry.member != null || entry.pendingOutgoing != null
				|| !entry.discovery.isActive() || !outgoing.isActive()) return false;
		entry.pendingOutgoing = outgoing;
		return true;
	}

	private synchronized boolean publish(Admission entry, ClusterNode member, TCPMessageSocket outgoing) {
		if (stopped || admissions.get(entry.identity) != entry || entry.member != null || !entry.discovery.isActive()
				|| entry.pendingOutgoing != outgoing || !matches(entry, member.id()) || !outgoing.isActive()) return false;
		member.setComSocket(outgoing);
		if (cluster.getNodes().putIfAbsent(member.id(), member) != null) return false;
		entry.nodeId = member.id();
		entry.pendingOutgoing = null;
		entry.member = member;
		watchOutgoing(entry, outgoing);
		if (entry.incoming != null && entry.incoming.isActive()) {
			if (entry.incomingReady) registerIncoming(entry);
			entry.incoming.config().setAutoRead(true);
		}
		return true;
	}

	synchronized boolean replaceDiscovery(String identity, ClusterNode member, TCPMessageSocket replacement) {
		var entry = admissions.get(identity);
		if (stopped || entry == null || entry.member != member || !replacement.isActive()
				|| cluster.getNodes().get(member.id()) != member) return false;
		if (replacement == entry.discovery) return true;
		if (entry.discovery.isActive()) return false;
		entry.discovery = replacement;
		member.setDiscoverySocket(replacement);
		return true;
	}

	synchronized boolean replaceOutgoing(String identity, ClusterNode member, TCPMessageSocket discovery,
			TCPMessageSocket previous, TCPMessageSocket replacement) {
		var entry = admissions.get(identity);
		if (stopped || entry == null || entry.member != member || cluster.getNodes().get(member.id()) != member
				|| entry.discovery != discovery || !entry.discovery.isActive()
				|| member.getComSocket() != previous || !replacement.isActive()) return false;
		member.setComSocket(replacement);
		watchOutgoing(entry, replacement);
		return true;
	}

	synchronized void abort(Admission entry) {
		if (entry.member == null && admissions.remove(entry.identity, entry)) {
			closeJoinSockets(entry);
		}
	}

	synchronized boolean removeDisconnected(ClusterNode member) {
		var found = admissions.values().stream().filter(entry -> entry.member == member).findFirst();
		if (stopped || found.isEmpty()) return false;
		var entry = found.get();
		restoreRoute(entry);
		if (isActive(member.getComSocket()) || isActive(entry.incoming)
				|| !cluster.getNodes().remove(member.id(), member)) return false;
		admissions.remove(entry.identity, entry);
		if (entry.incoming != null) {
			cluster.getCommunicationSpi().getCommClients().remove(member.id(), entry.incoming);
			entry.incoming.close();
		}
		return true;
	}

	synchronized void stop() {
		stopped = true;
		var entries = List.copyOf(admissions.values());
		admissions.clear();
		for (var entry : entries) closeJoinSockets(entry);
	}

	private static void closeJoinSockets(Admission entry) {
		if (entry.incoming != null) entry.incoming.close();
		if (entry.pendingOutgoing != null) entry.pendingOutgoing.close();
	}

	private synchronized boolean isCurrent(Admission entry, TCPMessageSocket socket) {
		return !stopped && admissions.get(entry.identity) == entry && entry.incoming == socket
				&& entry.member != null && cluster.getNodes().get(entry.nodeId) == entry.member;
	}

	private synchronized void removeIncoming(Admission entry, TCPMessageSocket socket) {
		if (entry.incoming != socket) return;
		entry.incoming = null;
		entry.incomingReady = false;
		if (entry.nodeId != null) cluster.getCommunicationSpi().getCommClients().remove(entry.nodeId, socket);
	}

	private synchronized void incomingReady(Admission entry, TCPMessageSocket socket) {
		if (stopped || admissions.get(entry.identity) != entry || entry.incoming != socket || !socket.isActive()) return;
		entry.incomingReady = true;
		if (entry.member != null && cluster.getNodes().get(entry.nodeId) == entry.member) registerIncoming(entry);
	}

	private void registerIncoming(Admission entry) {
		cluster.getCommunicationSpi().getCommClients().put(entry.nodeId, entry.incoming);
		restoreRoute(entry);
	}

	private void watchOutgoing(Admission entry, TCPMessageSocket socket) {
		socket.closeFuture().addListener(ignored -> outgoingClosed(entry, socket));
	}

	private synchronized void outgoingClosed(Admission entry, TCPMessageSocket socket) {
		if (!stopped && admissions.get(entry.identity) == entry && cluster.getNodes().get(entry.nodeId) == entry.member
				&& entry.member.getComSocket() == socket) restoreRoute(entry);
	}

	private void restoreRoute(Admission entry) {
		if (!isActive(entry.member.getComSocket()) && entry.incomingReady && isActive(entry.incoming)) {
			entry.member.setComSocket(entry.incoming);
		}
	}

	private static boolean isActive(TCPMessageSocket socket) {
		return socket != null && socket.isActive();
	}

	private static boolean matches(Admission entry, String nodeId) {
		return nodeId == null || (entry.nodeId == null || nodeId.equals(entry.nodeId))
				&& (entry.incomingNodeId == null || nodeId.equals(entry.incomingNodeId));
	}
}
