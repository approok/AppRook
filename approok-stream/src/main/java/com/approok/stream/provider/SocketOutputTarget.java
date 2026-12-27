package com.approok.stream.provider;

import java.io.EOFException;
import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

import com.approok.core.Context;
import com.approok.core.async.Future;
import com.approok.core.async.Promise;
import com.approok.core.json.JsonObject;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.buffer.Buffer;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommTimeoutException;
import com.approok.core.socket.tcp.NetworkClientConfig;
import com.approok.core.telemetry.StreamTransferDiagnostics;
import com.approok.core.telemetry.StreamTransferDiagnostics.Outcome;
import com.approok.core.utils.AppRookUUID;
import com.approok.stream.chain.AbstractChain;
import com.approok.stream.chain.ChainLink;
import com.approok.stream.socket.ChainLinkSocket;
import com.approok.stream.socket.StreamClient;
import com.approok.stream.type.ChainType;
import com.approok.stream.type.OutputTargetStatus;
import com.approok.stream.type.OutputType;
import com.approok.stream.type.StreamTCPMessageCode;

import io.netty.channel.ChannelFuture;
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
		super(AppRookUUID.timeBasedUUID().toString(), chainId, decompress);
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
		super(AppRookUUID.timeBasedUUID().toString(), chainId, decompress);
		this.networkConfig = new NetworkClientConfig();
		this.networkConfig.setEventLoopGroupThreads(1);
		this.streamClient = new StreamClient(context, networkConfig);
		this.streamClient.setRemoteAddress(remoteAddress);
	}

	/** {@return the inbound reply frame limit for the next connection, in bytes} */
	public int getMaxFrameBytes() {
		return streamClient.getMaxFrameBytes();
	}

	/**
	 * Sets the inbound serialized reply frame limit, excluding the TCP delimiter.
	 * Set this before initializing the target. The default is 4 MiB.
	 *
	 * @param maxFrameBytes positive maximum serialized frame size
	 * @return this target
	 */
	public SocketOutputTarget setMaxFrameBytes(int maxFrameBytes) {
		streamClient.setMaxFrameBytes(maxFrameBytes);
		return this;
	}

	@Override
	public Future<SocketChannel> init() throws Exception {
		return initializeOnce(promise -> {
			streamClient.connect().onSuccess(hndlrConn -> {
				setChannel(hndlrConn);
				channel.mSocketOutputTarget = this;
				hndlrConn.closeFuture().addListener(ignored -> observeClosed(hndlrConn));
				SocketOutputTarget.this.setStatus(OutputTargetStatus.READY);
				promise.tryComplete(hndlrConn);
			}).onFailure(hndlrFail -> {
				SocketOutputTarget.this.setStatus(OutputTargetStatus.FAILED);
				promise.tryFail(hndlrFail);
			});
		});

	}

    private final AtomicReference<Transfer> activeTransfer = new AtomicReference<>();
    private StreamTransferDiagnostics.Transfer observedTransfer;

    private void observeClosed(ChainLinkSocket socket) {
        Transfer pending;
        synchronized (activeTransfer) {
            if (channel != socket) return;
            pending = activeTransfer.get();
            if (pending == null && observedTransfer != null) {
                observedTransfer.interrupt();
                observedTransfer = null;
            }
        }
        EOFException cause = new EOFException("Stream socket closed before the transfer completed");
        if (pending != null) pending.fail(cause);
        else notifyTransferEnd(cause);
    }

    /** Tracks the one in-flight link, its write result and its acknowledgement deadline. */
    private final class Transfer {
        final ChainLink link;
        final String chainId;
        final Long position;
        final Promise<Void> write;
        StreamTransferDiagnostics.Attempt observation;
        volatile long timer = -1;

        Transfer(ChainLink link, Promise<Void> write) {
            this.link = link;
            JsonObject info = link.getChainInfo();
            this.chainId = info == null ? null : info.getString("id");
            this.position = info == null ? null : info.getLong("position");
            this.write = write;
        }

        void cancelTimer() {
            if (timer >= 0) channel.getContext().cancel(timer);
        }

        void fail(Throwable error) {
            synchronized (activeTransfer) {
                if (activeTransfer.get() != this) return;
                setStatus(OutputTargetStatus.FAILED);
                observation.finish(Outcome.FAILED);
                observedTransfer = null;
                activeTransfer.set(null);
            }
            cancelTimer();
            notifyTransferEnd(error);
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
    public boolean acknowledgeTransfer(AbstractInteractMessage reply) {
        Transfer transfer = activeTransfer.get();
        if (transfer == null) return false;
        Buffer payload = reply.getPayload();
        if (payload == null) return false;
        Long position;
        try {
            JsonObject info = payload.toJsonObject();
            position = info.getLong("position");
            if (!Objects.equals(info.getString("id"), transfer.chainId) || !Objects.equals(position, transfer.position))
                return false;
        } finally { payload.release(); }
        synchronized (activeTransfer) {
            if (activeTransfer.get() != transfer) return false;
            if (isChainManaged() && (position == null || !acceptManagedReply(reply, transfer.link, position)))
                return false;
            boolean finalAck = reply.getCode() == StreamTCPMessageCode.STREAM_CHAIN_TRANSFER_COMPLATE;
            transfer.observation.finish(finalAck ? Outcome.FINAL_ACK : Outcome.ACKNOWLEDGED);
            if (finalAck) observedTransfer = null;
            activeTransfer.set(null);
        }
        transfer.cancelTimer();
        transfer.write.tryComplete(); // Receiving the ACK also proves the link was flushed.
        return true;
    }

    private boolean acceptManagedReply(AbstractInteractMessage reply, ChainLink link, long position) {
        boolean finalAck = reply.getCode() == StreamTCPMessageCode.STREAM_CHAIN_TRANSFER_COMPLATE;
        return !(channel.getChain() instanceof AbstractChain chain) || chain.acceptAcknowledgement(link, finalAck, position);
    }

    /** Indicates that closure is coordinated by the sending chain. */
    public final boolean isChainManaged() {
        return isTrackedByChain();
    }

    @Override
    public Future<Void> write(ChainLink chainLink) {
        return Future.future(promise -> {
            Transfer transfer = new Transfer(chainLink, promise);
            String rejection = null;
            synchronized (activeTransfer) {
                if (isClosing()) rejection = "Transfer target is closed";
                else if (getStatus() == OutputTargetStatus.FAILED) rejection = "Transfer target has failed";
                else if (!activeTransfer.compareAndSet(null, transfer)) rejection = "Previous link is still awaiting its ACK";
                else {
                    var info = chainLink == null ? null : chainLink.getChainInfo();
                    var position = info == null ? null : info.getValue("position");
                    if (observedTransfer == null) {
                        Object type = info == null ? null : info.getValue("type");
                        Object size = info == null ? null : info.getValue("chainSize");
                        observedTransfer = StreamTransferDiagnostics.begin(
                                type == ChainType.FILE || ChainType.FILE.name().equals(type),
                                size instanceof Number n && n.longValue() >= 0 ? n.longValue() : null);
                    }
                    transfer.observation = observedTransfer.startPart(chainLink == null ? null : chainLink.sourceStartPosition(),
                            position instanceof Number n && n.longValue() >= 0 ? n.longValue() : null);
                }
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
                var frame = chainLink.serialize().toComBuff();
                int frameBytes = frame.readableBytes();
                channel.writeAndFlush(frame).addListener(write -> {
                    if (write.isSuccess()) {
                        transfer.observation.written(frameBytes);
                        promise.tryComplete();
                    }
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
        return closeOnce(promise -> {
            Transfer pending = activeTransfer.get();
            if (pending != null) pending.fail(new IOException("Transfer target closed before ACK"));
            ChainLinkSocket socket = channel;
            if (socket == null || socket.closeFuture().isDone()) {
                streamClient.close();
                promise.tryComplete();
                return;
            }
            ChannelFuture closed = socket.close();
            if (closed.isDone()) finishClose(closed, promise);
            else closed.addListener(ignored -> finishClose(closed, promise));
        });

	}

    private void finishClose(ChannelFuture closed, Promise<Void> result) {
        streamClient.close();
        if (closed.isSuccess()) result.tryComplete();
        else result.tryFail(closed.cause());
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
