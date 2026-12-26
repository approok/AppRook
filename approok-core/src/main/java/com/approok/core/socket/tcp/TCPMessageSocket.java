package com.approok.core.socket.tcp;

import java.util.Set;

import io.netty.buffer.Unpooled;
import io.netty.util.AttributeKey;

import com.approok.core.buffer.Buffer;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.AbstractMessage;
import com.approok.core.message.TCPMessage;
import io.netty.channel.ChannelFuture;

/** TCP channel that sends and receives AppRook message envelopes. */
public class TCPMessageSocket extends AbstractMessageSocket {
	private static final AttributeKey<String> CLUSTER_PEER = AttributeKey.valueOf("approok.cluster-traffic-peer");
	private boolean boundedFrames;

	void installInboundFrameDecoder(int maxFrameBytes, boolean discovery) {
		boundedFrames = maxFrameBytes > 0;
		if (boundedFrames) pipeline().addLast(new TCPFrameDecoder(maxFrameBytes,
				getContext().tcpMemoryBudget(), discovery));
	}

	void receiveBytes(byte[] bytes, int socket) {
		Buffer input = boundedFrames ? Buffer.buffer(Unpooled.wrappedBuffer(bytes)) : Buffer.buffer(bytes);
		try {
			if (boundedFrames) processEof(Set.of(input));
			else internalInboundHandler.handle(input, socket);
		} finally {
			input.release();
		}
	}

	/**
	 * Associates transport measurements with the node that owns this communication socket.
	 *
	 * @param nodeId the node identifier
	 */
	public void observeClusterPeer(String nodeId) {
		var runtime = getContext();
		if (runtime == null || nodeId == null || nodeId.equals(runtime.id())) return;
		if (attr(CLUSTER_PEER).setIfAbsent(nodeId) == null) {
			pipeline().addFirst("clusterTcpTraffic", new ClusterTcpMeter(runtime, nodeId));
		}
	}

	/**
	 * Returns the cluster peer assigned by communication registration.
	 *
	 * @return the cluster peer's node identifier, or {@code null} if unknown
	 */
	public String clusterPeerId() {
		return attr(CLUSTER_PEER).get();
	}

	/** Creates a TCP message socket with default field values. */
	public TCPMessageSocket() {

	}

	/**
	 * Creates a TCP message socket with the supplied TCP server socket channel and ch.
	 *
	 * @param tcpServerSocketChannel TCP server socket channel for this operation
	 * @param ch ch for this operation
	 */
	public TCPMessageSocket(TCPServerSocketChannel tcpServerSocketChannel, java.nio.channels.SocketChannel ch) {
		super(tcpServerSocketChannel, ch);

	}

	@Override
	public ChannelFuture write(String msg) {
		return super.write(new TCPMessage(Buffer.buffer(msg)).setNodeId(getContext().id()).serialize().toComBuff());
	}

	public ChannelFuture write(Buffer msg) {
		return writeAndFlush(new TCPMessage(msg).setNodeId(getContext().getId()).serialize().toComBuff());

	}

	@Override
	public ChannelFuture write(AbstractMessage msg) {
		return write(((AbstractInteractMessage) msg).setNodeId(getContext().id()).serialize().toComBuff());
	}

	@Override
	public ChannelFuture writeAndFlush(String msg) {
		return writeAndFlush(new TCPMessage(Buffer.buffer(msg)).setNodeId(getContext().id()).serialize().toComBuff());
	}

	@Override
	public ChannelFuture writeAndFlush(AbstractInteractMessage msg) {
		return writeAndFlush(msg.setNodeId(getContext().id()).serialize().toComBuff());
	}

	@Override
	public ChannelFuture writeAndFlush(Buffer msg) {
		return super.writeAndFlush(new TCPMessage(msg).setNodeId(getContext().getId()).serialize().toComBuff());
	}

}
