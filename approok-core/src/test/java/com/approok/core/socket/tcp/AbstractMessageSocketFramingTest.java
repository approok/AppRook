package com.approok.core.socket.tcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.approok.core.buffer.Buffer;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.AbstractMessage;
import com.approok.core.message.TCPMessage;

import io.netty.channel.ChannelFuture;

class AbstractMessageSocketFramingTest {

	private static final int SOCKET_ID = 1;

	private static AbstractMessageSocket newSocket(List<AbstractInteractMessage> received) {
		AbstractMessageSocket socket = new AbstractMessageSocket() {
			@Override
			public ChannelFuture write(String msg) {
				return null;
			}

			@Override
			public ChannelFuture write(Buffer msg) {
				return null;
			}

			@Override
			public ChannelFuture write(AbstractMessage msg) {
				return null;
			}

			@Override
			public ChannelFuture writeAndFlush(String msg) {
				return null;
			}

			@Override
			public ChannelFuture writeAndFlush(Buffer msg) {
				return null;
			}

			@Override
			public ChannelFuture writeAndFlush(AbstractInteractMessage msg) {
				return null;
			}
		};
		socket.handler(received::add);
		return socket;
	}

	private static byte[] wireBytes(TCPMessage message) {
		byte[] body = message.serialize().getBytes();
		byte[] eom = TCPMessage.TCP_MESSAGE_INDICATOR.getBytes();
		byte[] wire = new byte[body.length + eom.length];
		System.arraycopy(body, 0, wire, 0, body.length);
		System.arraycopy(eom, 0, wire, body.length, eom.length);
		return wire;
	}

	private static byte[] wireBytes(int code) {
		return wireBytes((TCPMessage) new TCPMessage().setCode(code));
	}

	private static void feed(AbstractMessageSocket socket, byte[] wire, int from, int to) {
		socket.internalInboundHandler.handle(Buffer.buffer(Arrays.copyOfRange(wire, from, to)), SOCKET_ID);
	}

	@Test
	void deliversMessageWhenIndicatorSpansChunkBoundary() {
		List<AbstractInteractMessage> received = new ArrayList<>();
		AbstractMessageSocket socket = newSocket(received);

		byte[] wire = wireBytes(101);
		// Split inside "<EOM>" so neither chunk contains the full indicator.
		int split = wire.length - 3;

		feed(socket, wire, 0, split);
		assertTrue(received.isEmpty(), "message must not be delivered before the indicator completes");

		feed(socket, wire, split, wire.length);
		assertEquals(1, received.size(), "message must be delivered as soon as the indicator completes");
		assertEquals(101, received.get(0).getCode());
	}

	@Test
	void deliversMessageSplitInsidePayload() {
		List<AbstractInteractMessage> received = new ArrayList<>();
		AbstractMessageSocket socket = newSocket(received);

		byte[] wire = wireBytes(102);
		int split = wire.length / 2;

		feed(socket, wire, 0, split);
		assertTrue(received.isEmpty());

		feed(socket, wire, split, wire.length);
		assertEquals(1, received.size());
		assertEquals(102, received.get(0).getCode());
	}

	@Test
	void deliversBatchedMessagesInOrderAndKeepsRemainder() {
		List<AbstractInteractMessage> received = new ArrayList<>();
		AbstractMessageSocket socket = newSocket(received);

		byte[] first = wireBytes(201);
		byte[] second = wireBytes(202);
		byte[] third = wireBytes(203);

		// One chunk carrying two complete messages plus the beginning of a third.
		int partialThird = third.length / 2;
		byte[] chunk = new byte[first.length + second.length + partialThird];
		System.arraycopy(first, 0, chunk, 0, first.length);
		System.arraycopy(second, 0, chunk, first.length, second.length);
		System.arraycopy(third, 0, chunk, first.length + second.length, partialThird);

		socket.internalInboundHandler.handle(Buffer.buffer(chunk), SOCKET_ID);
		assertEquals(2, received.size());
		assertEquals(201, received.get(0).getCode());
		assertEquals(202, received.get(1).getCode());

		feed(socket, third, partialThird, third.length);
		assertEquals(3, received.size());
		assertEquals(203, received.get(2).getCode());
	}

	@Test
	void deliversLargeMessageArrivingInManySmallChunks() {
		List<AbstractInteractMessage> received = new ArrayList<>();
		AbstractMessageSocket socket = newSocket(received);

		TCPMessage large = (TCPMessage) new TCPMessage().setCode(301)
				.setPayload(Buffer.buffer(new byte[256 * 1024]));
		byte[] wire = wireBytes(large);

		int chunkSize = 4096;
		for (int from = 0; from < wire.length; from += chunkSize) {
			feed(socket, wire, from, Math.min(from + chunkSize, wire.length));
		}
		assertEquals(1, received.size());
		assertEquals(301, received.get(0).getCode());

		// The scan watermark must reset with the remainder buffer: a following
		// message on the same socket must still be delivered.
		byte[] next = wireBytes(302);
		feed(socket, next, 0, next.length);
		assertEquals(2, received.size());
		assertEquals(302, received.get(1).getCode());
	}
}
