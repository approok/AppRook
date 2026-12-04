package com.approok.core.socket.tcp;

import com.approok.core.Context;
import com.approok.core.traffic.TrafficDiagnostics.Protocol;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.FileRegion;

/** Counts successful transport writes once, on the sending side of an assigned cluster socket. */
final class ClusterTcpMeter extends ChannelOutboundHandlerAdapter {
	private final Context runtime;
	private final String peerNodeId;

	ClusterTcpMeter(Context runtime, String peerNodeId) {
		this.runtime = runtime;
		this.peerNodeId = peerNodeId;
	}

	@Override
	public void write(ChannelHandlerContext context, Object message, ChannelPromise promise) {
		long size = message instanceof ByteBuf bytes ? bytes.readableBytes()
				: message instanceof FileRegion region ? region.count() : 0;
		if (size <= 0) {
			context.write(message, promise);
			return;
		}
		ChannelPromise observed = promise.unvoid();
		observed.addListener(result -> {
			if (result.isSuccess()) runtime.trafficDiagnostics().record(runtime.id(), peerNodeId, Protocol.TCP, size);
		});
		context.write(message, observed);
	}
}
