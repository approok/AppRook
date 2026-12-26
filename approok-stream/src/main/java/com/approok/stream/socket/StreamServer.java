package com.approok.stream.socket;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.socket.AbstractServer;
import com.approok.core.socket.tcp.TCPServerConfig;
import com.approok.stream.chain.Chain;
import com.approok.stream.chain.ChainLink;
import com.approok.stream.chain.NewChainTransferRequest;
import com.approok.stream.handler.ChainLinkReceivedHandler;
import com.approok.stream.provider.OutputProvider;

import io.netty.bootstrap.ServerBootstrap;

/**
 * TCP endpoint for incoming transfer requests and stream links. Configure the
 * request callback and its output handling before listening.
 */
public class StreamServer extends AbstractServer<ChainLinkSocket> {

	private Map<String, Chain> chains = new ConcurrentHashMap<>();
	private volatile int maxFrameBytes = StreamFrameDecoder.DEFAULT_MAX_FRAME_BYTES;

	private List<ChainLinkReceivedHandler> chainLinkReceivedListeners;

	private Handler<NewChainTransferRequest> onNewChainTransferRequest;
	
	private Handler<ChainLink> onChainTransferException;

	/**
	 * Creates a stream server with the supplied hosting AppRook context, host and port.
	 *
	 * @param context hosting AppRook context
	 * @param host host for this operation
	 * @param port port for this operation
	 */
	public StreamServer(Context context, String host, int port) {
		super(context, host, port);
		try {
			setConfig(new TCPServerConfig().setHost(host).setPort(port));
		} catch (Exception e) {
			e.printStackTrace();
		}
	}

	/**
	 * Creates a stream server with the supplied hosting AppRook context and TCP server configuration.
	 *
	 * @param context hosting AppRook context
	 * @param tcpServerConfig TCP server configuration for this operation
	 */
	public StreamServer(Context context, TCPServerConfig tcpServerConfig) {
		super(context, tcpServerConfig);
	}

	/** {@return the inbound frame limit used for new connections, in bytes} */
	public int getMaxFrameBytes() {
		int tcpLimit = getConfig() instanceof TCPServerConfig tcp ? tcp.getMaxInboundFrameBytes() : 0;
		return tcpLimit > 0 ? Math.min(maxFrameBytes, tcpLimit) : maxFrameBytes;
	}

	/**
	 * Sets the inbound serialized frame limit, excluding the TCP delimiter.
	 * Set this before accepting the connection. Each accepted connection
	 * captures the current limit. The default is 4 MiB.
	 *
	 * @param maxFrameBytes positive maximum serialized frame size
	 * @return this server
	 */
	public StreamServer setMaxFrameBytes(int maxFrameBytes) {
		this.maxFrameBytes = StreamFrameDecoder.requirePositive(maxFrameBytes);
		return this;
	}

	@Override
	public void listen(Handler<AsyncResult<AbstractServer<ChainLinkSocket>>> handler) {
		ServerBootstrap b = new ServerBootstrap();
		getConfig().initSocketWorker(b, getAddress().isDomainSocket());
		b.group(mBossGroup, mWorkerGroup).channel(StreamServerSocketChannel.class)
				.childHandler(new StreamServerChannelInitializer(this, getConfig()));

		doBind(b).onComplete(hndlrDoBind -> {
			if (hndlrDoBind.succeeded()) {
				handler.handle(Future.succeededFuture(this));

				getContext().logger().info("Stream Server Started -> " + this);
			} else {
				mBossGroup.shutdownGracefully();
				mWorkerGroup.shutdownGracefully();
				handler.handle(Future.failedFuture(hndlrDoBind.cause()));
			}
		});
	}

	/**
	 * Adds the supplied chain link received listener to this stream server.
	 *
	 * @param handler callback invoked with the operation result
	 */
	public void addChainLinkReceivedListener(ChainLinkReceivedHandler handler) {
		if (chainLinkReceivedListeners == null) {
			chainLinkReceivedListeners = new ArrayList<ChainLinkReceivedHandler>();
		}
		chainLinkReceivedListeners.add(handler);
	}


	/**
	 * Invokes the chain link received.
	 *
	 * @param chainLink chain link for this operation
	 * @param outputProvider output provider for this operation
	 */
	public void invokeChainLinkReceived(ChainLink chainLink,OutputProvider outputProvider) {
		for (ChainLinkReceivedHandler handler : chainLinkReceivedListeners) {
			handler.linkReceived(chainLink,outputProvider);
		}
	}

	/** {@return the chain link received listeners} */
	public List<ChainLinkReceivedHandler> chainLinkReceivedListeners() {
		return chainLinkReceivedListeners;
	}


	/** {@return the chains} */
	public Map<String, Chain> getChains() {
		return chains;
	}

	/**
	 * Sets the chains.
	 *
	 * @param chains new chains
	 */
	public void setChains(Map<String, Chain> chains) {
		this.chains = chains;
	}

	/** {@return the on new chain transfer request} */
	public Handler<NewChainTransferRequest> onNewChainTransferRequest() {
		return onNewChainTransferRequest;
	}

	/**
	 * Registers the callback that sets up the receiver for a new chain.
	 * @param onNewChainTransferRequest transfer setup callback
	 */
	public void onNewChainTransferRequest(Handler<NewChainTransferRequest> onNewChainTransferRequest) {
		this.onNewChainTransferRequest = onNewChainTransferRequest;
	}

	/** {@return the on chain transfer exception} */
	public Handler<ChainLink> onChainTransferException() {
		return onChainTransferException;
	}

	/**
	 * Sets the on chain transfer exception.
	 *
	 * @param onChainTransferException callback for the on chain transfer exception event
	 */
	public void onChainTransferException(Handler<ChainLink> onChainTransferException) {
		this.onChainTransferException = onChainTransferException;
	}

	@Override
	public String getThreadFactoryPrefix() {
		return getConfig().isSsl() ? "tcp(tls)" : "tcp";
	}

}
