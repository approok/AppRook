package com.approok.core.socket.tcp;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.channel.FileRegion;

/** Counts child channel lifecycle and bytes on the transport side of TLS and framing. */
final class TCPConnectionMeter extends ChannelDuplexHandler {
	private final TCPListenerMetrics listener;
	private boolean connected;
	private Throwable handshakeFailure;
	private Throwable lastChannelFailure;

	TCPConnectionMeter(TCPListenerMetrics listener) {
		this.listener = listener;
	}

	@Override
	public void channelActive(ChannelHandlerContext context) {
		connected = true;
		listener.opened();
		context.fireChannelActive();
	}

	@Override
	public void channelInactive(ChannelHandlerContext context) {
		if (connected) {
			connected = false;
			listener.closed();
		}
		context.fireChannelInactive();
	}

	@Override
	public void channelRead(ChannelHandlerContext context, Object message) {
		if (message instanceof ByteBuf bytes) listener.bytesRead.add(bytes.readableBytes());
		context.fireChannelRead(message);
	}

	@Override
	public void write(ChannelHandlerContext context, Object message, ChannelPromise promise) {
		long size = message instanceof ByteBuf bytes ? bytes.readableBytes()
				: message instanceof FileRegion region ? region.count() : 0;
		ChannelPromise observed = promise.unvoid();
		observed.addListener(result -> {
			if (result.isSuccess()) {
				listener.bytesWritten.add(size);
			} else {
				listener.writeErrors.increment();
			}
		});
		context.write(message, observed);
	}

	void handshakeFailed(Throwable cause) {
		handshakeFailure = cause;
		listener.tlsHandshakeErrors.increment();
		if (sameFailure(cause, lastChannelFailure)) listener.channelErrors.decrement();
	}

	void channelFailed(Throwable cause) {
		if (sameFailure(cause, handshakeFailure)) return;
		lastChannelFailure = cause;
		listener.channelErrors.increment();
	}

	private static boolean sameFailure(Throwable first, Throwable second) {
		return first != null && second != null && (containsCause(first, second) || containsCause(second, first));
	}

	private static boolean containsCause(Throwable failure, Throwable expected) {
		for (int depth = 0; failure != null && depth < 16; depth++, failure = failure.getCause()) {
			if (failure == expected) return true;
		}
		return false;
	}
}
