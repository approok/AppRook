package com.approok.core.socket.tcp;

import com.approok.core.app.SecurityProfile;
import com.approok.core.app.WiApplication;
import com.approok.core.buffer.Buffer;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.TCPMessage;
import com.approok.core.socket.AbstractNetworkSocket;
import com.approok.core.type.TcpMessageCode;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.ssl.SslHandler;
import org.apache.commons.lang3.SerializationUtils;

import javax.net.ssl.SSLPeerUnverifiedException;
import java.net.InetSocketAddress;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** Base socket for receiving framed messages and sending replies. */
public abstract class AbstractMessageSocket extends AbstractNetworkSocket<AbstractInteractMessage> {

	/** Buffers. */
	protected final Map<Integer, Buffer> mBuffers = new HashMap<>();

	/**
	 * Per-socket scan watermark into the accumulated buffer: bytes before it were
	 * already searched on a previous chunk and cannot start an indicator. Without
	 * it every chunk would re-scan the whole accumulated buffer (quadratic on
	 * large multi-chunk messages, executed on the netty IO thread).
	 */
	private final Map<Integer, Integer> mScanOffsets = new HashMap<>();
	private Runnable messageErrorObserver;
	private ClusterMessageDecoder clusterMessages;

	void acceptClusterMessages(ClusterMessageDecoder decoder) {
		clusterMessages = decoder;
	}

	boolean requiresClusterPeerAuthentication() {
		return clusterMessages != null && clusterMessages.requiresAuthentication();
	}

	@Override
	protected void doClose() throws Exception {
		try {
			super.doClose();
		} finally {
			if (clusterMessages != null) {
				mBuffers.values().forEach(Buffer::release);
				mBuffers.clear();
				mScanOffsets.clear();
			}
		}
	}

	void observeMessageErrors(Runnable observer) {
		messageErrorObserver = observer;
	}

	/** Creates a message socket with default field values. */
	public AbstractMessageSocket() {
	}

	/**
	 * Creates a message socket with the supplied server socket channel and ch.
	 *
	 * @param serverSocketChannel server socket channel for this operation
	 * @param ch ch for this operation
	 */
	public AbstractMessageSocket(NioServerSocketChannel serverSocketChannel, java.nio.channels.SocketChannel ch) {
		super(serverSocketChannel, ch);
	}

	/** Internal inbound handler. */
	public TCPInternalMessageHandler internalInboundHandler = new TCPInternalMessageHandler() {

		@Override
		public void handle(Buffer message, int socket) {
			try {

				Buffer currentBuffer = mBuffers.get(socket);

				if (currentBuffer == null) {
					mBuffers.put(socket, Buffer.buffer());
					currentBuffer = mBuffers.get(socket);
				}

				// Always accumulate first and search the ACCUMULATED bytes: the
				// indicator can span two TCP read chunks, in which case neither
				// chunk contains it completely and a fully received message
				// would otherwise sit here until the next message arrives.
				currentBuffer.appendBuffer(message);

				byte[] eom = TCPMessage.TCP_MESSAGE_INDICATOR.getBytes();

				int searchFrom = mScanOffsets.getOrDefault(socket, 0);

				Set<Buffer> transactions = new LinkedHashSet<>();
				int readFrom = 0;
				int eomIndex;
				while ((eomIndex = indexOf(currentBuffer, eom, Math.max(readFrom, searchFrom))) != -1) {
					if (eomIndex > readFrom) {
						transactions.add(currentBuffer.getBuffer(readFrom, eomIndex));
					}
					readFrom = eomIndex + eom.length;
				}

				if (readFrom > 0) {
					mBuffers.put(socket,
							Buffer.buffer(currentBuffer.getBytes(readFrom, currentBuffer.length())));
					// The remainder was fully searched except its trailing bytes,
					// which may hold the beginning of a split indicator.
					mScanOffsets.put(socket,
							Math.max(0, (currentBuffer.length() - readFrom) - (eom.length - 1)));
					try {
						processEof(transactions);
					} finally {
						if (clusterMessages != null) transactions.forEach(Buffer::release);
						currentBuffer.release();
					}
				} else {
					mScanOffsets.put(socket,
							Math.max(searchFrom, currentBuffer.length() - (eom.length - 1)));
				}
			} catch (Exception e) {
				if (messageErrorObserver != null) messageErrorObserver.run();
				if (exceptionCaught() != null) {
					exceptionCaught().handle(e);
				} else {
					e.printStackTrace();
				}
			}

		}
	};

	private static int indexOf(Buffer buffer, byte[] pattern, int fromIndex) {
		int max = buffer.length() - pattern.length;
		for (int i = fromIndex; i <= max; i++) {
			int j = 0;
			while (j < pattern.length && buffer.getByte(i + j) == pattern[j]) {
				j++;
			}
			if (j == pattern.length) {
				return i;
			}
		}
		return -1;
	}

	// Check the actual channel before opening a Java object stream, including for bounded frames.
	private void verifyClusterPeer() throws SSLPeerUnverifiedException {
		var tls = pipeline().get(SslHandler.class);
		if (tls != null) {
			if (tls.handshakeFuture().isSuccess()) {
				var session = tls.engine().getSession();
				if (session.getLocalPrincipal() != null && session.getPeerPrincipal() != null) return;
			}
		} else if (!requiresClusterPeerAuthentication() && getContext() != null
				&& loopback(localAddress()) && loopback(remoteAddress())) {
			var context = getContext();
			var profile = context instanceof WiApplication app
					? SecurityProfile.forDeployment(app) : context.getAppRookConfig().getSecurityProfile();
			if (profile == SecurityProfile.DEVELOPMENT) return;
		}
		throw new SSLPeerUnverifiedException("Cluster peer has not been authenticated");
	}

	private static boolean loopback(InetSocketAddress endpoint) {
		return endpoint != null && !endpoint.isUnresolved() && endpoint.getAddress().isLoopbackAddress();
	}

	/**
	 * Processes the eof.
	 *
	 * @param transactions transactions for this operation
	 */
	protected void processEof(Set<Buffer> transactions) {

		// Per-message isolation: one failing handler must not silently drop the
		// remaining messages of the same framing batch.
		for (Buffer transactionItem : transactions) {
			AbstractInteractMessage tcpMessage;
			try {
				if (clusterMessages != null) verifyClusterPeer();
				byte[] bytes = transactionItem.getBytes();
				tcpMessage = clusterMessages == null ? SerializationUtils.deserialize(bytes) : clusterMessages.read(bytes);
			} catch (Exception rejected) {
				if (messageErrorObserver != null) messageErrorObserver.run();
				if (clusterMessages != null) {
					if (isRegistered()) close();
					if (exceptionCaught() != null) exceptionCaught().handle(rejected);
					return;
				}
				rejected.printStackTrace();
				continue;
			}
			try {
				tcpMessage.setSocket(this);
				if (tcpMessage.getCode() == TcpMessageCode.TCP_SERVER_HEALT_CHECK_REQUEST) {
					onHealthCheckHandler().handle(tcpMessage);
				} else {
					if (handler() != null) {
						handler().handle(tcpMessage);
					}
				}
			} catch (Exception e) {
				if (messageErrorObserver != null) messageErrorObserver.run();
				e.printStackTrace();
			}
		}

	}

}
