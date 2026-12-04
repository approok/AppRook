package com.approok.stream.provider;

import com.approok.core.Context;
import com.approok.core.async.Future;
import com.approok.core.buffer.Buffer;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommTimeoutException;
import com.approok.core.socket.tcp.NetworkClientConfig;
import com.approok.core.utils.WiUUID;
import com.approok.stream.chain.ChainLink;
import com.approok.stream.socket.ChainLinkSocket;
import com.approok.stream.socket.StreamClient;
import com.approok.stream.type.OutputTargetStatus;
import com.approok.stream.type.OutputType;

import io.netty.channel.socket.SocketChannel;

/**
 * Sends links over one stream client connection. Only one link acknowledgement can
 * be pending at a time. Close the target after the transfer completes.
 */
public class SocketOutputTarget extends AbstractOutputTarget<SocketChannel> {

	private StreamClient streamClient;
	private ChainLinkSocket channel;
	private NetworkClientConfig networkConfig;

	/**
	 * Creates a socket output target using the supplied settings.
	 *
	 * @param context hosting AppRook context
	 * @param id identifier
	 * @param chainId transfer chain identifier
	 * @param remoteAddress destination socket address
	 * @param networkConfig network configuration for this operation
	 * @param decompress chunk decompression setting
	 */
	public SocketOutputTarget(Context context, String id, String chainId, SocketAddress remoteAddress,
			NetworkClientConfig networkConfig, boolean decompress) {
		super(id, chainId, decompress);
		this.networkConfig=networkConfig;
		this.streamClient = new StreamClient(context, networkConfig);
		this.streamClient.setRemoteAddress(remoteAddress);
	}

	/**
	 * Creates a socket output target using the supplied settings.
	 *
	 * @param context hosting AppRook context
	 * @param chainId transfer chain identifier
	 * @param remoteAddress destination socket address
	 * @param networkConfig network configuration for this operation
	 * @param decompress chunk decompression setting
	 */
	public SocketOutputTarget(Context context, String chainId, SocketAddress remoteAddress,
			NetworkClientConfig networkConfig, boolean decompress) {
		super(WiUUID.timeBasedUUID().toString(), chainId, decompress);
		this.networkConfig=networkConfig;
		this.streamClient = new StreamClient(context, networkConfig);
		this.streamClient.setRemoteAddress(remoteAddress);
	}

	/**
	 * Creates a socket output target using the supplied settings.
	 *
	 * @param id identifier
	 * @param chainId transfer chain identifier
	 * @param context hosting AppRook context
	 * @param remoteAddress destination socket address
	 * @param decompress chunk decompression setting
	 */
	public SocketOutputTarget(String id, String chainId, Context context, SocketAddress remoteAddress,
			boolean decompress) {
		super(id, chainId, decompress);
		this.networkConfig = new NetworkClientConfig();
		this.networkConfig.setEventLoopGroupThreads(1);
		this.streamClient = new StreamClient(context, networkConfig);
		this.streamClient.setRemoteAddress(remoteAddress);
	}

	/**
	 * Creates a socket output target with the supplied hosting AppRook context, transfer chain identifier, destination socket address and chunk decompression setting.
	 *
	 * @param context hosting AppRook context
	 * @param chainId transfer chain identifier
	 * @param remoteAddress destination socket address
	 * @param decompress chunk decompression setting
	 */
	public SocketOutputTarget(Context context, String chainId, SocketAddress remoteAddress, boolean decompress) {
		super(WiUUID.timeBasedUUID().toString(), chainId, decompress);
		this.networkConfig = new NetworkClientConfig();
		this.networkConfig.setEventLoopGroupThreads(1);
		this.streamClient = new StreamClient(context, networkConfig);
		this.streamClient.setRemoteAddress(remoteAddress);
	}

	@Override
	public Future<SocketChannel> init() throws Exception {
		return Future.future(promise -> {
			streamClient.connect().onSuccess(hndlrConn -> {
				setChannel(hndlrConn);
				channel.mSocketOutputTarget = this;
				SocketOutputTarget.this.setStatus(OutputTargetStatus.READY);
				promise.tryComplete(hndlrConn);
			}).onFailure(hndlrFail -> {
				SocketOutputTarget.this.setStatus(OutputTargetStatus.FAILED);
				promise.tryFail(hndlrFail);
			});
		});

	}

    private final java.util.concurrent.atomic.AtomicReference<Transfer> activeTransfer =
            new java.util.concurrent.atomic.AtomicReference<>();

    /** Tracks the one in-flight link, its write result and its acknowledgement deadline. */
    private final class Transfer {
        final ChainLink link;
        final com.approok.core.async.Promise<Void> write;
        volatile long timer = -1;

        Transfer(ChainLink link, com.approok.core.async.Promise<Void> write) {
            this.link = link;
            this.write = write;
        }

        void cancelTimer() {
            if (timer >= 0) channel.getContext().cancel(timer);
        }

        void fail(Throwable error) {
            synchronized (activeTransfer) {
                if (activeTransfer.get() != this) return;
                setStatus(OutputTargetStatus.FAILED);
                activeTransfer.set(null);
            }
            cancelTimer();
            write.tryFail(error);
            if (onTransferException() != null) {
                try { onTransferException().handle(error); }
                catch (RuntimeException observerError) {
                    System.getLogger(SocketOutputTarget.class.getName()).log(System.Logger.Level.ERROR,
                            "Transfer error callback failed", observerError);
                }
            }
        }
    }

    /**
     * A late ACK must not finish a different link or trigger its observers.
     *
     * @param reply reply for this operation
     * @return whether the operation succeeded
     */
    public boolean acknowledgeTransfer(com.approok.core.message.AbstractInteractMessage reply) {
        Transfer transfer = activeTransfer.get();
        if (transfer == null) return false;
        Buffer payload = reply.getPayload();
        if (payload == null) return false;
        try {
            com.approok.core.json.JsonObject info = payload.toJsonObject();
            if (!java.util.Objects.equals(info.getString("id"), transfer.link.getChainInfo().getString("id"))
                    || !java.util.Objects.equals(info.getLong("position"), transfer.link.getChainInfo().getLong("position")))
                return false;
        } finally { payload.release(); }
        synchronized (activeTransfer) {
            if (!activeTransfer.compareAndSet(transfer, null)) return false;
        }
        transfer.cancelTimer();
        transfer.write.tryComplete(); // Receiving the ACK also proves the link was flushed.
        return true;
    }

    @Override
    public Future<Void> write(ChainLink chainLink) {
        return Future.future(promise -> {
            Transfer transfer = new Transfer(chainLink, promise);
            String rejection = null;
            synchronized (activeTransfer) {
                if (getStatus() == OutputTargetStatus.FAILED) rejection = "Transfer target has failed";
                else if (!activeTransfer.compareAndSet(null, transfer)) rejection = "Previous link is still awaiting its ACK";
            }
            if (rejection != null) { promise.tryFail(new IllegalStateException(rejection)); return; }
            try {
                channel.setCurrentChainLink(chainLink);
                channel.onTransferFailure(transfer::fail);
                transfer.timer = channel.getContext().timer(ignored -> transfer.fail(
                        new CommTimeoutException(networkConfig.getSocketTimeout())),
                        channel.eventLoop(), networkConfig.getSocketTimeout());
                channel.mTimeoutTimerId = transfer.timer;
                if (activeTransfer.get() != transfer) { transfer.cancelTimer(); return; }
                // Flushing and the remote ACK have separate outcomes. Only the active
                // transfer owns its ACK timer; serialization copies the payload bytes.
                channel.writeAndFlush(chainLink.serialize().toComBuff()).addListener(write -> {
                    if (write.isSuccess()) promise.tryComplete();
                    else transfer.fail(write.cause());
                });
            } catch (Exception error) { transfer.fail(error); }
        });
    }

	@Override
	public SocketChannel getChannel() {
		return channel;
	}

	@Override
	public Future<Void> close() {
        return Future.future(promise -> {
            Transfer pending = activeTransfer.get();
            if (pending != null) pending.fail(new java.io.IOException("Transfer target closed before ACK"));
            SocketOutputTarget.this.streamClient.close();
			channel.close().addListener(h -> {
				if (h.isSuccess()) {
					promise.tryComplete();
				} else {
					promise.tryFail(h.cause());
				}
			});
		});

	}

	@Override
	public OutputType getType() {
		return OutputType.SOCKET;
	}

	/**
	 * Sets the channel.
	 *
	 * @param channel new channel
	 */
	public void setChannel(ChainLinkSocket channel) {
		this.channel = channel;
	}

	/** {@return the network configuration} */
	public NetworkClientConfig getNetworkConfig() {
		return networkConfig;
	}

	/**
	 * Sets the network configuration.
	 *
	 * @param networkConfig new network configuration
	 */
	public void setNetworkConfig(NetworkClientConfig networkConfig) {
		this.networkConfig = networkConfig;
	}

}
