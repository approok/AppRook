package com.approok.core.eventbus;

import com.approok.core.cluster.Cluster;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.cluster.discovery.Discovery;
import com.approok.core.cluster.discovery.Discovery.MemberConnection;
import com.approok.core.eventbus.EventBusConfig.SessionValidation;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.core.type.NodeType;
import com.approok.core.type.TcpMessageCode;
import io.netty.channel.ChannelFuture;

/** Local-only binding of one session request to its authenticated mesh connection. */
public final class SessionRoute {
	private final Cluster cluster;
	private final Discovery discovery;
	private final ClusterNode peer;
	private final MemberConnection binding;
	private final String topic;
	private final String requestId;
	private final boolean outbound;

	private SessionRoute(Cluster cluster, Discovery discovery, ClusterNode peer, MemberConnection binding,
			EventBusMessage request, boolean outbound) {
		this.cluster = cluster;
		this.discovery = discovery;
		this.peer = peer;
		this.binding = binding;
		this.topic = request.getTopic();
		this.requestId = request.getId();
		this.outbound = outbound;
	}

	static SessionRoute bind(Cluster cluster, SessionValidation policy, EventBusMessage request,
			ClusterNode peer, TCPMessageSocket socket, boolean outbound) {
		if (cluster == null || peer == null || socket == null || request.getId() == null
				|| request.isOneWay() || request.isLocal() || request.isTerminated()
				|| !policy.topic().equals(request.getTopic())
				|| request.getCode() != TcpMessageCode.TCP_COM_EVENT_BUS_REQUEST
				|| cluster.getContext().nodeType() != (outbound ? NodeType.RestAPIApp : NodeType.AuthApp)
				|| peer.nodeType() != (outbound ? NodeType.AuthApp : NodeType.RestAPIApp)
				|| cluster.getNodeById(peer.id()) != peer || peer.getComSocket() != socket) return null;
		var discovery = cluster.getDiscoverySpi();
		if (discovery == null) return null;
		var binding = discovery.currentMemberConnection(peer.id(), socket);
		if (binding == null || binding.socket() != socket || !peer.id().equals(binding.peerId())
				|| !policy.authMemberUri().equals(outbound ? binding.peerUri() : binding.localUri())
				|| !policy.restMemberUris().contains(outbound ? binding.localUri() : binding.peerUri())) return null;
		return new SessionRoute(cluster, discovery, peer, binding, request, outbound);
	}

	private boolean current() {
		return cluster.getDiscoverySpi() == discovery && cluster.getNodeById(binding.peerId()) == peer
				&& cluster.getContext().nodeType() == (outbound ? NodeType.RestAPIApp : NodeType.AuthApp)
				&& peer.nodeType() == (outbound ? NodeType.AuthApp : NodeType.RestAPIApp)
				&& peer.getComSocket() == binding.socket() && binding.socket().isActive()
				&& binding.equals(discovery.currentMemberConnection(binding.peerId(), binding.socket()));
	}

	private boolean matches(EventBusMessage message) {
		return message.getSocket() == binding.socket() && requestId.equals(message.getId())
				&& topic.equals(message.getTopic()) && !message.isLocal() && !message.isOneWay();
	}

	/** Write only on the original socket while the discovery admission is still current. */
	public ChannelFuture write(ClusterNode target, AbstractInteractMessage request) {
		synchronized (discovery) {
			if (!outbound || target != peer || !(request instanceof EventBusMessage message)
					|| !matches(message) || request.getCode() != TcpMessageCode.TCP_COM_EVENT_BUS_REQUEST
					|| !cluster.getContext().id().equals(message.getNodeId()) || !current()) {
				throw new IllegalStateException("Session validation connection unavailable");
			}
			return binding.socket().writeAndFlush(message.serialize().toComBuff());
		}
	}

	/** Check both success and failure frames before claiming a pending callback. */
	public boolean accepts(AbstractInteractMessage reply) {
		return outbound && reply instanceof EventBusMessage message && matches(message)
				&& binding.peerId().equals(reply.getNodeId()) && reply.isTerminated()
				&& (reply.getCode() == TcpMessageCode.TCP_COM_EVENT_BUS_RESPONSE && reply.succeeded()
					|| reply.getCode() == TcpMessageCode.TCP_COM_EVENT_BUS_REQUEST_FAIL && reply.failed())
				&& current();
	}

	ChannelFuture reply(EventBusMessage message, java.util.function.Supplier<ChannelFuture> write) {
		synchronized (discovery) {
			if (outbound || !matches(message) || !cluster.getContext().id().equals(message.getNodeId())
					|| !current()) return null;
			return write.get();
		}
	}
}
