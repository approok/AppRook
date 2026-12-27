package com.approok.core.socket;

import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.async.Promise;
import com.approok.core.tls.SSLContextHelper;
import com.approok.core.socket.tcp.AbstractTCPServerConfig;
import com.approok.core.threading.AppRookThreadFactory;
import com.approok.core.utils.UtilNetwork;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.handler.ssl.SslContext;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnixDomainSocketAddress;

/**
 * Manages the lifecycle of a Netty TCP listener, including connection tracking and optional TLS.
 * Extend it to create your own typed socket and channel initializer for each accepted connection.
 *
 * @param <T> socket or transport type
 * @author muharrem ugurelli
 */
public abstract class AbstractServer<T> {

	private Context context;
	private volatile SocketAddress address;
	private AbstractTCPServerConfig config;
	private Handler<Throwable> exceptionCaught;
	/** Client connected. */
	protected Handler<T> clientConnected;
	/** Client connection failure. */
	protected Handler<Throwable> clientConnectionFailure;

	/** Client closed. */
	protected Handler<T> clientClosed;
	/** Boss group. */
	protected EventLoopGroup mBossGroup;
	/** Worker group. */
	protected EventLoopGroup mWorkerGroup;
	/** TLS context. */
	protected SslContext mSslContext;
	/** TLS context helper. */
	protected SSLContextHelper mSslContextHelper;
	private NioEventLoopGroup eventLoopGroup;

	private Handler<AbstractNetworkSocket<?>> onHealthcheckRequest;

	static final boolean SSL = true;

	/**
	 * Create a TCP server with default server configuration
	 *
	 * @param context context for this operation
	 * @param host host for this operation
	 * @param port port for this operation
	 */
	public AbstractServer(Context context, String host, int port) {
		this.setContext(context);
		this.address = SocketAddress.inetSocketAddress(port, host);
		initEventLoops();
	}

	/**
	 * Same as {@link #AbstractServer(Context, String, int)} but with already
	 * created {@link NioEventLoopGroup}
	 *
	 * @param context context for this operation
	 * @param host host for this operation
	 * @param port port for this operation
	 * @param eventLoopGroup event loop group for this operation
	 */
	public AbstractServer(Context context, String host, int port, NioEventLoopGroup eventLoopGroup) {
		this.setContext(context);
		this.setEventLoopGroup(eventLoopGroup);
		this.address = SocketAddress.inetSocketAddress(port, host);
		initEventLoops();
	}

	/**
	 * Create a TCP server with the given context and server configuration
	 *
	 * @param context context for this operation
	 * @param tcpServerConfig TCP server configuration for this operation
	 */
	public AbstractServer(Context context, AbstractTCPServerConfig tcpServerConfig) {
		this.setContext(context);
		this.config = tcpServerConfig;

		String bindHost = tcpServerConfig.getHost();
		int bindPort = tcpServerConfig.getPort();

		if (tcpServerConfig.getHost().contains("/")) {
			try {
				InetAddress address = UtilNetwork.availableIpAddressFromSubnet(bindHost);
				if (address == null) {
					throw new Exception("No available bind address for the given subnet -> " + bindHost);
				}
				bindHost = address.getHostAddress();
			} catch (Exception e) {
				e.printStackTrace();
				return;
			}
		}

		this.address = SocketAddress.inetSocketAddress(bindPort, bindHost);
		initEventLoops();
	}

	/**
	 * Same as {@link #AbstractServer(Context, AbstractTCPServerConfig)} but with
	 * already created {@link NioEventLoopGroup}
	 *
	 * @param context context for this operation
	 * @param tcpServerConfig TCP server configuration for this operation
	 * @param eventLoopGroup event loop group for this operation
	 */
	public AbstractServer(Context context, AbstractTCPServerConfig tcpServerConfig, NioEventLoopGroup eventLoopGroup) {
		this.setContext(context);
		this.config = tcpServerConfig;
		this.setEventLoopGroup(eventLoopGroup);
		String bindHost = tcpServerConfig.getHost();
		int bindPort = tcpServerConfig.getPort();

		if (tcpServerConfig.getHost().contains("/")) {
			try {
				InetAddress address = UtilNetwork.availableIpAddressFromSubnet(bindHost);
				if (address == null) {
					throw new Exception("No available bind address for the given subnet -> " + bindHost);
				}
				bindHost = address.getHostAddress();
			} catch (Exception e) {
				e.printStackTrace();
				return;
			}
		}

		this.address = SocketAddress.inetSocketAddress(bindPort, bindHost);
		initEventLoops();
	}

	/** Initializes the event loops for this server. */
	public void initEventLoops() {
		if (getEventLoopGroup() == null) {
			int threads = -1;
			try {
			    if (getConfig() != null) {
			        threads = getConfig().getWorkerThreads();
			    }
			} catch (Throwable ignore) {}

			if (threads > 0) {
			    setEventLoopGroup(new NioEventLoopGroup(
			            threads,
			            new AppRookThreadFactory("wilabs-" + getThreadFactoryPrefix() + "-" + this.address.host() + "-")));
			} else {
			    setEventLoopGroup(new NioEventLoopGroup(
			            new AppRookThreadFactory("wilabs-" + getThreadFactoryPrefix() + "-" + this.address.host() + "-")));
			}

		}
		mBossGroup = getEventLoopGroup();
		mWorkerGroup = getEventLoopGroup();

	}

	/**
	 * Binds the configured address and starts handling accepted connections.
	 *
	 * @param handler callback receiving the listening server or a bind failure
	 */
	public abstract void listen(Handler<AsyncResult<AbstractServer<T>>> handler);

	/**
	 * Returns future for the channel result.
	 *
	 * @param b value to write
	 * @return future for the channel result
	 */
	protected Future<Channel> doBind(ServerBootstrap b) {
	    Promise<Channel> promise = Promise.promise();

	    context.runOnContext(bindServer -> {
	        try {
	            java.net.SocketAddress localAddress;
	            if (address.isDomainSocket()) {
	                localAddress = UnixDomainSocketAddress.of(address.path());
	            } else {
	                localAddress = new InetSocketAddress(address.host(), address.port());
	            }

	            ChannelFuture bindFuture = b.bind(localAddress);

	            bindFuture.addListener(hndlrBind -> {
	                if (hndlrBind.isSuccess()) {
	                    Channel ch = bindFuture.channel();
	                    promise.tryComplete(ch);

	                    ch.closeFuture().addListener(cf -> {
	                         context.logger().info("Server channel closed -> " + this);
	                    });

	                } else {
	                    promise.tryFail(hndlrBind.cause());
	                }
	            });

	        } catch (Exception e) {
	            e.printStackTrace();
	            promise.tryFail(e);
	        }
	    });

	    return promise;
	}


	/**
	 * Requests graceful shutdown of the boss and worker groups, including a group supplied
	 * by the caller. The shutdown continues asynchronously after this method returns.
	 */
	public void stop() {
	    try {
	        if (mBossGroup != null && mWorkerGroup != null && mBossGroup == mWorkerGroup) {
	            mBossGroup.shutdownGracefully();
	            return;
	        }

	        if (mBossGroup != null) {
	            mBossGroup.shutdownGracefully();
	        }
	        if (mWorkerGroup != null) {
	            mWorkerGroup.shutdownGracefully();
	        }
	    } catch (Exception e) {
	        e.printStackTrace();
	    }
	}

	/**
	 * Installs the handler invoked when the server accepts a client.
	 * @param handler callback receiving the client socket
	 * @return this server
	 */
	public AbstractServer<T> onClientConnected(Handler<T> handler) {
		this.clientConnected = handler;
		return this;
	}

	/**
	 * Installs the handler invoked when a client connection closes.
	 * @param handler callback receiving the closed socket
	 * @return this server
	 */
	public AbstractServer<T> onClientClosed(Handler<T> handler) {
		this.clientClosed = handler;
		return this;
	}

	/** {@return the client closed} */
	public Handler<T> onClientClosed() {
		return this.clientClosed;
	}

	/**
	 * Sets the client connection failure.
	 *
	 * @param handler callback for the operation result
	 */
	public void onClientConnectionFailure(Handler<Throwable> handler) {
		this.clientConnectionFailure = handler;
	}

	/** {@return the context} */
	public Context getContext() {
		return context;
	}

	/**
	 * Sets the context.
	 *
	 * @param context new context
	 */
	public void setContext(Context context) {
		this.context = context;
	}

	/** {@return the configuration} */
	public AbstractTCPServerConfig getConfig() {
		return config;
	}

	/**
	 * Sets the configuration.
	 *
	 * @param config new configuration
	 */
	public void setConfig(AbstractTCPServerConfig config) {
		this.config = config;
	}

	@Override
	public String toString() {
		return "[ address=" + address + ", SSL/TLS=" + getConfig().isSsl() + "]";
	}

	/** {@return the address} */
	public SocketAddress getAddress() {
		return address;
	}

	/**
	 * Sets the address.
	 *
	 * @param address new address
	 */
	public void setAddress(SocketAddress address) {
		this.address = address;
	}

	/** {@return the client connected} */
	public Handler<T> getClientConnected() {
		return clientConnected;
	}

	/**
	 * Sets the client connected.
	 *
	 * @param clientConnected callback for the connection outcome
	 */
	public void setClientConnected(Handler<T> clientConnected) {
		this.clientConnected = clientConnected;
	}

	/** {@return the client connection failure} */
	public Handler<Throwable> getClientConnectionFailure() {
		return clientConnectionFailure;
	}

	/** {@return the exception caught} */
	public Handler<Throwable> onExceptionCaught() {
		return exceptionCaught;
	}

	/**
	 * Sets the exception caught.
	 *
	 * @param exceptionCaught callback for the exception caught event
	 */
	public void onExceptionCaught(Handler<Throwable> exceptionCaught) {
		this.exceptionCaught = exceptionCaught;
	}

	/** {@return the event loop group} */
	public NioEventLoopGroup getEventLoopGroup() {
		return eventLoopGroup;
	}

	/**
	 * Sets the event loop group.
	 *
	 * @param eventLoopGroup new event loop group
	 */
	public void setEventLoopGroup(NioEventLoopGroup eventLoopGroup) {
		this.eventLoopGroup = eventLoopGroup;
	}

	/** {@return the thread factory prefix} */
	public abstract String getThreadFactoryPrefix();

	/** {@return the on healthcheck request} */
	public Handler<AbstractNetworkSocket<?>> onHealthcheckRequest() {
		return onHealthcheckRequest;
	}

	/**
	 * Sets the on healthcheck request.
	 *
	 * @param onHealthcheckRequest callback for the on healthcheck request event
	 */
	public void onHealthcheckRequest(Handler<AbstractNetworkSocket<?>> onHealthcheckRequest) {
		this.onHealthcheckRequest = onHealthcheckRequest;
	}

	/** {@return the worker group} */
	public EventLoopGroup getWorkerGroup() {
		return mWorkerGroup;
	}

}
