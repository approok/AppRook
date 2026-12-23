package com.approok.stream.socket;

import java.util.Set;
import java.util.function.BiConsumer;

import org.apache.commons.lang3.SerializationUtils;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.AbstractMessage;
import com.approok.core.message.TCPMessage;
import com.approok.core.socket.tcp.AbstractMessageSocket;
import com.approok.stream.chain.Chain;
import com.approok.stream.chain.ChainLink;
import com.approok.stream.provider.OutputTarget;
import com.approok.stream.provider.SocketOutputTarget;
import com.approok.stream.type.StreamTCPMessageCode;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;

/**
 * Netty channel carrying stream data and acknowledgement envelopes. It dispatches
 * received messages to the current transfer or the application's inbound handlers.
 */
public class ChainLinkSocket extends AbstractMessageSocket {

	private Chain chain;
    private Handler<Throwable> transferFailure;
	private BiConsumer<AbstractInteractMessage, ChannelFuture> finalReplyObserver;

	void observeFinalReply(BiConsumer<AbstractInteractMessage, ChannelFuture> observer) {
		finalReplyObserver = observer;
	}
    /**
     * Sets the transfer failure.
     *
     * @param handler callback for the operation result
     */
    public void onTransferFailure(Handler<Throwable> handler) { transferFailure = handler; }
    /** {@return the transfer failure} */
    public Handler<Throwable> onTransferFailure() { return transferFailure; }
	private Handler<ChainLink> onChainLinkTransferComplated;
	private Handler<ChainLink> onChainTransferException;
	private Handler<ChainLinkSocket> onChainTransferComplated;
	@JsonIgnore
	private ChainLink currentChainLink;
	/** Timeout timer ID. */
	public long mTimeoutTimerId;
	/** Socket output target. */
	@JsonIgnore
	public OutputTarget<?> mSocketOutputTarget;

	/**
	 * Creates a chain link socket with the supplied stream server socket channel and ch.
	 *
	 * @param streamServerSocketChannel stream server socket channel for this operation
	 * @param ch ch for this operation
	 */
	public ChainLinkSocket(StreamServerSocketChannel streamServerSocketChannel, java.nio.channels.SocketChannel ch) {
		super(streamServerSocketChannel, ch);
	}

	/** Creates a chain link socket with default field values. */
	public ChainLinkSocket() {
	}

	void installInboundFrames(int maxFrameBytes) {
		pipeline().addLast(new StreamFrameDecoder(maxFrameBytes, getContext().tcpMemoryBudget()));
		pipeline().addLast(new SimpleChannelInboundHandler<ByteBuf>() {
			@Override
			protected void channelRead0(ChannelHandlerContext ctx, ByteBuf frame) {
				try {
					dispatchFrame(ByteBufUtil.getBytes(frame));
				} catch (Exception error) {
					error.printStackTrace();
				}
			}
		});
	}

	@Override
	protected void processEof(Set<Buffer> transactions) {
		try {
			for (Buffer transaction : transactions) {
				dispatchFrame(transaction.getBytes());
			}
			System.gc();
		} catch (Exception error) {
			error.printStackTrace();
		}
	}

	private void dispatchFrame(byte[] serialized) {
		Object message = SerializationUtils.deserialize(serialized);
		if (message instanceof ChainLink link) {
			currentChainLink = link;
			link.setSocket(this);
			if (handler() != null) handler().handle(link);
		} else if (message instanceof TCPMessage reply) {
			reply.setSocket(this);
			if (handleTransferMessage(reply) && chain != null) chain.linkMessageReceived().handle(reply);
		}
	}

    private boolean handleTransferMessage(AbstractInteractMessage event) {
        switch (event.getCode()) {
        case StreamTCPMessageCode.STREAM_CHAIN_LINK_TRANSFER_COMPLATE:
        case StreamTCPMessageCode.STREAM_CHAIN_TRANSFER_COMPLATE:
            if (mSocketOutputTarget instanceof SocketOutputTarget target) {
                if (!target.acknowledgeTransfer(event)) return false;
            } else {
                getContext().cancel(mTimeoutTimerId);
            }
            notifyObserver(onChainLinkTransferComplated, currentChainLink);
            if (mSocketOutputTarget != null)
                notifyObserver(mSocketOutputTarget.onChainLinkTransferComplated(), currentChainLink);
            if (event.getCode() == StreamTCPMessageCode.STREAM_CHAIN_TRANSFER_COMPLATE && !isManaged())
                close();
            return true;
        case StreamTCPMessageCode.STREAM_CHAIN_TRANSFER_EXCEPTION:
            try {
                if (transferFailure != null) notifyObserver(transferFailure, event.cause());
                else if (mSocketOutputTarget != null)
                    notifyObserver(mSocketOutputTarget.onTransferException(), event.cause());
                notifyObserver(onChainTransferException, currentChainLink);
            } finally {
                if (!isManaged()) close();
            }
            return true;
        default:
            return false;
        }
    }

    private boolean isManaged() {
        return mSocketOutputTarget instanceof SocketOutputTarget target && target.isChainManaged();
    }

    private static <T> void notifyObserver(Handler<T> observer, T value) {
        if (observer == null) return;
        try {
            observer.handle(value);
        } catch (RuntimeException error) {
            System.getLogger(ChainLinkSocket.class.getName()).log(System.Logger.Level.ERROR,
                    "Stream socket observer failed", error);
        }
    }

	/**
	 * Writes the supplied data to the configured destination.
	 *
	 * @param chainLink chain link for this operation
	 * @return future representing the operation outcome
	 */
	public ChannelFuture write(ChainLink chainLink) {
		return super.write(chainLink.serialize().toComBuff());
	}

	/**
	 * Serializes the supplied link and writes it through the socket pipeline.
	 *
	 * @param chainLink link to send
	 * @return transport future for the write
	 */
	public ChannelFuture writeAndFlush(ChainLink chainLink) {
		return super.writeAndFlush(chainLink.serialize().toComBuff());
	}

	@Override
	public ChannelFuture write(String msg) {
		throw new RuntimeException("Method not supported!");
	}

	public ChannelFuture write(Buffer msg) {
		throw new RuntimeException("Method not supported!");

	}

	@Override
	public ChannelFuture write(AbstractMessage msg) {
		throw new RuntimeException("Method not supported!");
	}

	@Override
	public ChannelFuture writeAndFlush(String msg) {
		throw new RuntimeException("Method not supported!");
	}

	@Override
	public ChannelFuture writeAndFlush(AbstractInteractMessage msg) {
		ChannelFuture write = writeAndFlush(msg.setNodeId(getContext().id()).serialize().toComBuff());
		if (finalReplyObserver != null && msg.getCode() == StreamTCPMessageCode.STREAM_CHAIN_TRANSFER_COMPLATE)
			finalReplyObserver.accept(msg, write);
		return write;
	}

	@Override
	public ChannelFuture writeAndFlush(Buffer msg) {
		throw new RuntimeException("Method not supported!");
	}

	/** {@return the chain} */
	public Chain getChain() {
		return chain;
	}

	/**
	 * Sets the chain.
	 *
	 * @param chain new chain
	 */
	public void setChain(Chain chain) {
		this.chain = chain;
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

	/** {@return the current chain link} */
	@JsonIgnore
	public ChainLink getCurrentChainLink() {
		return currentChainLink;
	}

	/**
	 * Sets the current chain link.
	 *
	 * @param currentChainLink new current chain link
	 */
	public void setCurrentChainLink(ChainLink currentChainLink) {
		this.currentChainLink = currentChainLink;
	}

	/** {@return the on chain transfer completed} */
	public Handler<ChainLinkSocket> onChainTransferComplated() {
		return onChainTransferComplated;
	}

	/**
	 * Sets the on chain transfer completed.
	 *
	 * @param onChainTransferComplated callback for the on chain transfer completed event
	 */
	public void onChainTransferComplated(Handler<ChainLinkSocket> onChainTransferComplated) {
		this.onChainTransferComplated = onChainTransferComplated;
	}

}
