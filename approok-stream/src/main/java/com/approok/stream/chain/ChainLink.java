package com.approok.stream.chain;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.approok.core.Context;
import com.approok.core.async.Future;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.TCPMessage;
import com.approok.core.socket.AbstractNetworkSocket;
import com.approok.stream.type.ChainType;
import com.approok.stream.type.StreamTCPMessageCode;

import io.netty.channel.ChannelFuture;

/**
 * Wire envelope for one part of a transfer. A link carries the chain identity and
 * progress metadata as well as its payload.
 */
public class ChainLink extends AbstractInteractMessage {

	private static final long serialVersionUID = 5604065539846181150L;

	/** Metadata describing the transfer chain. */
	private JsonObject chainInfo;
	private transient Long sourceStartPosition;
	private transient volatile Future<Void> targetCleanup;

	/** Returns the shared local target cleanup while the provider's close hook runs. */
	@JsonIgnore
	public final Future<Void> targetCleanup() {
		return targetCleanup;
	}

	/**
	 * Shares the local cleanup with provider delegates. This state never travels over the wire.
	 * @param cleanup shared local target cleanup, or null after cleanup has settled
	 */
	@JsonIgnore
	public final void shareTargetCleanup(Future<Void> cleanup) {
		targetCleanup = cleanup;
	}

	/** Creates a link with an empty payload. */
	public ChainLink() {
		super(Buffer.buffer());
	}

	/**
	 * Creates a link carrying the supplied bytes.
	 *
	 * @param buffer payload buffer
	 */
	public ChainLink(Buffer buffer) {
		super(buffer);
	}

	/**
	 * Copies the link and shares the source link's chain metadata reference.
	 *
	 * @param other link to copy
	 */
	public ChainLink(ChainLink other) {
		super(other);
		this.chainInfo = other.chainInfo;
		this.sourceStartPosition = other.sourceStartPosition;

	}

	/**
	 * Creates a chain link from the supplied buffer.
	 *
	 * @param buffer buffer for this operation
	 * @return the resulting chain link
	 */
	public static ChainLink fromBuffer(Buffer buffer) {
		return Json.decodeValue(buffer, ChainLink.class);
	}

	/**
	 * Creates a link with the supplied payload and a serialization of the chain metadata.
	 *
	 * @param chain chain that supplies transfer metadata
	 * @param buffer payload buffer
	 * @return new chain link
	 */
	public static ChainLink create(AbstractChain chain, Buffer buffer) {
		ChainLink chainStream = new ChainLink(buffer);
		chainStream.chainInfo = chain.toJson();
		return chainStream;
	}

	/** Returns the locally measured start offset, when the sender read the source part. */
	@JsonIgnore
	public Long sourceStartPosition() {
		return sourceStartPosition;
	}

	void recordSourceStart(long position) {
		sourceStartPosition = position;
	}

	/** Acknowledges the current link to request the next link over the assigned socket. */
	public void nextChainLink() {
		getSocket().writeAndFlush(new TCPMessage().setPayload(getChainInfo().toBuffer())
				.setCode(StreamTCPMessageCode.STREAM_CHAIN_LINK_TRANSFER_COMPLATE).setSocket(getSocket()));
	}

	/**
	 * Sends the chain completion notification over the assigned socket.
	 *
	 * @return transport future for the completion notification
	 */
	public ChannelFuture coplateChainTransfer() {
		return getSocket().writeAndFlush(new TCPMessage().setPayload(getChainInfo().toBuffer())
				.setCode(StreamTCPMessageCode.STREAM_CHAIN_TRANSFER_COMPLATE).setSocket(getSocket()));

	}
	
	/**
	 * Reports a failed chain transfer to the peer over the assigned socket.
	 *
	 * @param cause transfer failure to report
	 * @return transport future for the failure notification
	 */
	public ChannelFuture sendTransferException(Throwable cause) {
		return getSocket().writeAndFlush(new TCPMessage().setCause(cause)
				.setCode(StreamTCPMessageCode.STREAM_CHAIN_TRANSFER_EXCEPTION).setSocket(getSocket()));

	}

	@Override
	public ChainLink setPayload(Buffer payload) {
		return (ChainLink) super.setPayload(payload);
	}

	@Override
	public ChainLink copy() {
		return new ChainLink(this);
	}

	@Override
	public AbstractInteractMessage setSocket(AbstractNetworkSocket<AbstractInteractMessage> socket) {
		return (ChainLink) super.setSocket(socket);
	}

	@Override
	public ChainLink setNodeId(String nodeId) {
		return (ChainLink) super.setNodeId(nodeId);
	}

	@Override
	public ClusterNode getNode(Context context) {
		return null;
	}

	@Override
	public ChainLink setCode(int code) {
		return (ChainLink) super.setCode(code);
	}

	/** {@return the chain link size} */
	@JsonIgnore
	public long getChainLinkSize() {
		return getPayload().length();
	}

	/** {@return the transfer chain identifier} */
	public String getChainId() {
		return getChainInfo().getString("id");
	}

	/** {@return the chain type} */
	public ChainType getChainType() {
		return (ChainType) getChainInfo().getValue("type");
	}

	/** {@return the chain size} */
	public long getChainSize() {
		return getChainInfo().getLong("chainSize");
	}

	/** {@return the chain position} */
	public long chainPosition() {
		return getChainInfo().getLong("position");
	}

	/** {@return whether compress payload is set} */
	public Boolean isCompressPayload() {
		return getChainInfo().getBoolean("compressPayload");
	}

	/** {@return whether chain completed is set} */
	public Boolean isChainComplated() {
		return getChainInfo().getBoolean("complated");
	}

	/** {@return the completion rate} */
	@JsonIgnore
	public double getCompletionRate() {
		return getChainSize() == 0 ? (Boolean.TRUE.equals(isChainComplated()) ? 100 : 0)
				: (double) chainPosition() / (double) getChainSize() * 100;
	}

	/** {@return the chain link number} */
	@JsonIgnore
	public int chainLinkNumber() {
		return (int) Math.ceil(chainPosition() / (getChainInfo().getDouble("bufferSize")));
	}

	/** {@return whether first chain link is set} */
	@JsonIgnore
	public boolean isFirstChainLink() {
		return getChainSize() == 0 ? Boolean.TRUE.equals(isChainComplated()) : chainLinkNumber() == 1;
	}

	/** {@return whether last chain link is set} */
	@JsonIgnore
	public boolean isLastChainLink() {
		return chainLinkNumber() == Math.ceil(getChainSize() / getChainInfo().getDouble("bufferSize"));
	}

	@Override
	public String toString() {
		return "[chainId=" + getChainInfo().getString("id") + ", size=" + getChainLinkSize() + ", chainSize="
				+ getChainSize() + ", chainLinkNumber=" + chainLinkNumber() + ", isFirst=" + isFirstChainLink()
				+ ", isLast=" + isLastChainLink() + "]";
	}

	/** {@return the metadata describing the transfer chain} */
	public JsonObject getChainInfo() {
		return chainInfo;
	}

	/**
	 * Sets the metadata describing the transfer chain.
	 *
	 * @param chainInfo metadata describing the transfer chain
	 */
	public void setChainInfo(JsonObject chainInfo) {
		this.chainInfo = chainInfo;
	}
}
