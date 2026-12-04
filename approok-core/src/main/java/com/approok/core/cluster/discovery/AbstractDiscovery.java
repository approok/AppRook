package com.approok.core.cluster.discovery;

import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.cluster.Cluster;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.tcp.TCPClient;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.core.type.TcpMessageCode;

/**
 * Provides the shared state and lifecycle for cluster discovery. Extend it to add another
 * discovery transport, and supply the membership operations and consumer registry required by
 * {@link Discovery} .
 */
public abstract class AbstractDiscovery implements Discovery {

	private final Context context;
	private final DiscoveryConfig config;

	/**
	 * Creates a discovery with the supplied context and configuration.
	 *
	 * @param context context for this operation
	 * @param config settings to use
	 */
	public AbstractDiscovery(Context context,DiscoveryConfig config) {
		this.context = context;
		this.config=config;
		init();
	}

	@Override
	public void createComSocket(SocketAddress comAddress, Handler<AsyncResult<TCPMessageSocket>> handler) {
        com.approok.core.async.Promise<TCPMessageSocket> completion = com.approok.core.async.Promise.promise();
        completion.onComplete(handler);
        try {
			TCPClient client = new TCPClient(getContext(), getConfig().getClientConfig()).setRemoteAddress(comAddress);
			client.connect().onSuccess(clientSocket -> {
				try {

					clientSocket.handler(hndlrMessage -> {
						cluster().getCommunicationSpi().getMessageReceiveHandler().handle(hndlrMessage);
					});

					// If the socket closes, forward to CommunicationSpi onClientClosed so Cluster.leaveClosedNodes can run.
					try {
						clientSocket.onConnectionClosed(hndlrClose -> {
							try {
								Handler<TCPMessageSocket> h = cluster().getCommunicationSpi().onClientClosed();
								if (h != null) {
									h.handle((TCPMessageSocket) hndlrClose);
								}
							} catch (Exception ignore) {
							}
						});
					} catch (Exception ignore) {
					}

					completion.tryComplete((TCPMessageSocket) clientSocket);
				} catch (Exception e) {
					completion.tryFail(e);
				}
			}).onFailure(handleFail -> {
				completion.tryFail(handleFail);
			});
		} catch (Exception e) {
			e.printStackTrace();
			completion.tryFail(e);
		}
	}
	
	@Override
	public void processMeshStatus(AbstractInteractMessage message) {
		// no-op by default
	}

	@Override
	public Context getContext() {
		return context;
	}



	/** {@return the cluster} */
	public Cluster cluster() {
		return context.cluster();
	}

	@Override
	public DiscoveryConfig getConfig() {
		return config;
	}


}