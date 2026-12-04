package com.approok.stream.chain;

import java.util.Base64;
import java.util.List;
import java.util.function.Supplier;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.approok.core.Context;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;
import com.approok.core.json.JsonObject;
import com.approok.core.message.TCPMessage;
import com.approok.core.socket.tcp.NetworkClientConfig;
import com.approok.stream.provider.OutputProvider;
import com.approok.stream.provider.OutputTarget;
import com.approok.stream.provider.SocketOutputTarget;
import com.approok.stream.socket.ChainLinkSocket;
import com.approok.stream.type.ChainType;
import com.approok.stream.type.SendDataMode;
import com.approok.stream.type.StreamTCPMessageCode;

/**
 * Manages common metadata, callbacks, and link dispatch. Subclasses supply input
 * reads and close the concrete source.
 */
public abstract class AbstractChain implements Chain {

	private static final long serialVersionUID = 5021306504017357931L;
	/** Hosting AppRook context. */
	private Context context;
	/** Identifier. */
	private String id;
	/** Type. */
	private ChainType type;
	/** Data. */
	private JsonObject data;
	/** Send data mode. */
	private SendDataMode sendDataMode = DEFAULT_SEND_DATA_MODE;
	/** Chain size. */
	private long chainSize;
	/** Buffer size. */
	private int bufferSize;
	/** Position. */
	private long position;
	/** Completed. */
	private boolean complated;

	/** On chain link transfer completed. */
	private Handler<ChainLink> onChainLinkTransferComplated;
	/** On chain link transfer exception. */
	private Handler<ChainLink> onChainLinkTransferException;
	/** On chain transfer completed. */
	private Handler<ChainLink> onChainTransferComplated;

	/** Stored payload. */
	@JsonIgnore
	private Buffer storedPayload;

	/** Current chain link. */
	@JsonIgnore
	private ChainLink currentChainLink;

	/** Output provider. */
	@JsonIgnore
	private OutputProvider outputProvider;

	private transient volatile SingleTargetTransfer transfer;
	private transient Exception readFailure;
	private transient volatile Future<Void> inputClosure;

	/**
	 * Creates a chain and connects provider errors to its link error callback when a provider is supplied.
	 *
	 * @param context hosting AppRook context
	 * @param outputProvider provider receiving outgoing links, or {@code null} when no provider is assigned
	 */
	public AbstractChain(Context context, OutputProvider outputProvider) {
		this.outputProvider = outputProvider;
		this.context = context;
		NetworkClientConfig clientConfig = new NetworkClientConfig();
		clientConfig.setEventLoopGroupThreads(1);
		if (outputProvider != null) {
			
			if (outputProvider.getCipher() != null) {
				setData(new JsonObject());
				byte[] rawKey = outputProvider.getCipher()
						.encryptWithPublicKey(outputProvider.getSessionKey().getEncoded());
				getData().put("KEY", Base64.getEncoder().encodeToString(rawKey));
				getData().put("IV", Base64.getEncoder().encodeToString(outputProvider.getSessionIv().getIV()));
			}

			outputProvider.onExceptionCaught(h -> {
				if (transfer == null && currentChainLink != null && onChainLinkTransferException != null) {
					currentChainLink.setCause(h);
					onChainLinkTransferException.handle(currentChainLink);
				}
			});
		}
	}

	/**
	 * Builds a link with the current chain metadata and the supplied payload.
	 *
	 * @param peyload payload buffer for this link
	 * @return link to transmit
	 */
	public ChainLink createLink(Buffer peyload) {
		ChainLink chainLink = new ChainLink(peyload);
		chainLink.setCode(StreamTCPMessageCode.STREAM_CHAIN_LINK_PAYLOAD);
		chainLink.setChainInfo(toJson());
		switch (getSendDataMode()) {
		case ALL_PART:
			if (getData() != null) {
				chainLink.getChainInfo().put("data", getData().toString());
			}
			break;
		case FIRST_PART:
			if (getData() != null && chainLink.isFirstChainLink()) {
				chainLink.getChainInfo().put("data", getData().toString());
			}
			break;
		case LAST_PART:
			if (getData() != null && chainLink.isLastChainLink()) {
				chainLink.getChainInfo().put("data", getData().toString());
			}
			break;
		case NEVER:
			break;
		default:
			break;

		}

		return chainLink;
	}

	/** Link message received. */
	private Handler<TCPMessage> linkMessageReceived = new Handler<TCPMessage>() {
		@Override
		public void handle(TCPMessage event) {
			SingleTargetTransfer active = transfer;
			if (active != null) {
				active.reply(event);
				return;
			}
			if (currentChainLink != null) {
				currentChainLink.setSocket(event.getSocket());
			}
			switch (event.getCode()) {
			case StreamTCPMessageCode.STREAM_CHAIN_LINK_TRANSFER_COMPLATE: {
				if (onChainLinkTransferComplated != null) {
					onChainLinkTransferComplated.handle(currentChainLink);
				}
				sendNextChainLink();
				break;
			}

			case StreamTCPMessageCode.STREAM_CHAIN_TRANSFER_COMPLATE: {
				close();
				outputProvider.close(currentChainLink).onComplete(r -> {
					if (onChainLinkTransferComplated != null) {
						onChainLinkTransferComplated.handle(currentChainLink);
					}
					if (onChainTransferComplated != null) {
						onChainTransferComplated.handle(currentChainLink);
					}
				});
				break;
			}

			case StreamTCPMessageCode.STREAM_CHAIN_TRANSFER_EXCEPTION: {
				outputProvider.close(currentChainLink).onComplete(r -> {
					if (onChainLinkTransferException != null) {
						currentChainLink.setCause(event.cause());
						onChainLinkTransferException.handle(currentChainLink);
					}
				});

				break;
			}
			default:
				throw new IllegalArgumentException("Unexpected value: " + event.getCode());
			}
		}
	};

	/**
	 * Initializes matching targets and sends the first available link. Subsequent links
	 * follow as link-completion notifications arrive.
	 */
	@Override
	public void send() {
		SingleTargetTransfer singleTarget = null;
		synchronized (this) {
			if (transfer != null) return;
			List<OutputTarget<?>> outputs = outputProvider == null ? null : outputProvider.getOutputs();
			List<OutputTarget<?>> targets = outputs == null ? List.of() : outputs.stream()
					.filter(target -> id != null && id.equals(target.getChainId())).toList();
			if (targets.size() <= 1) {
				singleTarget = new SingleTargetTransfer(this, outputProvider, targets.isEmpty() ? null : targets.getFirst());
				transfer = singleTarget;
				singleTarget.observeTarget();
			}
		}
		if (singleTarget != null) {
			singleTarget.start();
			return;
		}
		outputProvider.initOutputs(id).onSuccess(h -> {
			outputProvider.getOutputs().forEach(o -> {
				if (o instanceof SocketOutputTarget) {
					((ChainLinkSocket) ((SocketOutputTarget) o).getChannel()).setChain(this);
				}
			});
			sendNextChainLink();
		}).onFailure(f -> {
			f.printStackTrace();
		});

	}

	/** Lets the socket claim a valid ACK before running any application callbacks. */
	public final boolean acceptAcknowledgement(ChainLink link, boolean finalAck, long acknowledgedPosition) {
		SingleTargetTransfer active = transfer;
		return active == null || active.acknowledge(link, finalAck, acknowledgedPosition);
	}

	final void rememberReadFailure(Exception cause) {
		readFailure = cause;
	}

	final ChainLink readForTransfer() throws Exception {
		readFailure = null;
		ChainLink link = nextChainLink();
		if (readFailure != null) throw readFailure;
		return link;
	}

	final synchronized void closeSource(Supplier<Future<Void>> close) {
		if (inputClosure == null) inputClosure = close.get();
	}

	final void resetSourceClosure() {
		inputClosure = null;
	}

	final Future<Void> closeTransferInput() {
		close();
		Future<Void> result = inputClosure;
		return result == null ? Future.succeededFuture() : result;
	}

	private void sendNextChainLink() {
		currentChainLink = nextChainLink();
		if (currentChainLink != null) {
			outputProvider.write(currentChainLink).onFailure(f -> {
				if (onChainLinkTransferException != null) {
					currentChainLink.setCause(f);
					onChainLinkTransferException.handle(currentChainLink);
				}
			});

		}
	}

	@Override
	public JsonObject toJson() {
		JsonObject jsonObject = new JsonObject();
		jsonObject.put("id", id);
		jsonObject.put("chainSize", chainSize);
		jsonObject.put("bufferSize", bufferSize);
		jsonObject.put("complated", complated);
		jsonObject.put("position", position);
		jsonObject.put("type", getType());
		return jsonObject;
	}

	@Override
	public String getId() {
		return id;
	}

	/**
	 * Sets the identifier.
	 *
	 * @param chainId transfer chain identifier
	 * @return this chain
	 */
	public AbstractChain setId(String chainId) {
		this.id = chainId;
		return this;
	}

	@Override
	public long getPosition() {
		return position;
	}

	/**
	 * Sets the position.
	 *
	 * @param position new position
	 * @return this chain
	 */
	public AbstractChain setPosition(long position) {
		this.position = position;
		return this;
	}

	public boolean isComplated() {
		return complated;
	}

	/**
	 * Sets the completed.
	 *
	 * @param complated new completed
	 */
	public void setComplated(boolean complated) {
		this.complated = complated;
	}

	@JsonIgnore
	public double getCompletionRate() {
		return chainSize == 0 ? (complated ? 100 : 0) : (double) position / (double) chainSize * 100;
	}

	@Override
	public long getChainSize() {
		return chainSize;
	}

	/**
	 * Sets the chain size.
	 *
	 * @param chainSize new chain size
	 */
	public void setChainSize(long chainSize) {
		this.chainSize = chainSize;
	}

	@Override
	public Buffer getStoredPayload() {
		return storedPayload;
	}

	@Override
	public void setStoredPayload(Buffer storedPayload) {
		this.storedPayload = storedPayload;
	}

	/** {@return the buffer size} */
	public int getBufferSize() {
		return bufferSize;
	}

	/**
	 * Sets the buffer size.
	 *
	 * @param bufferSize new buffer size
	 */
	public void setBufferSize(int bufferSize) {
		this.bufferSize = bufferSize;
	}

	@Override
	public Handler<TCPMessage> linkMessageReceived() {
		return linkMessageReceived;
	}

	@Override
	public Context getContext() {
		return context;
	}

	@Override
	public void setContext(Context context) {
		this.context = context;
	}

	@Override
	public Handler<ChainLink> onChainLinkTransferComplated() {
		return onChainLinkTransferComplated;
	}

	@Override
	public void onChainLinkTransferComplated(Handler<ChainLink> event) {
		this.onChainLinkTransferComplated = event;

	}

	@Override
	public Handler<ChainLink> onChainLinkTransferException() {
		return onChainLinkTransferException;
	}

	@Override
	public void onChainLinkTransferException(Handler<ChainLink> event) {
		this.onChainLinkTransferException = event;
	}

	@Override
	public Handler<ChainLink> onChainTransferComplated() {
		return onChainTransferComplated;
	}

	@Override
	public void onChainTransferComplated(Handler<ChainLink> event) {
		this.onChainTransferComplated = event;

	}

	/** {@return the current chain link} */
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

	public ChainType getType() {
		return type;
	}

	/**
	 * Sets the type.
	 *
	 * @param type new type
	 */
	public void setType(ChainType type) {
		this.type = type;
	}

	@Override
	public OutputProvider getOutputProvider() {
		return outputProvider;
	}

	@Override
	public void setOutputProvider(OutputProvider outputProvider) {
		this.outputProvider = outputProvider;
	}

	@Override
	public JsonObject getData() {
		return data;
	}

	@Override
	public void setData(JsonObject data) {
		this.data = data;
	}

	/** {@return the send data mode} */
	public SendDataMode getSendDataMode() {
		return sendDataMode;
	}

	/**
	 * Sets the send data mode.
	 *
	 * @param sendDataMode new send data mode
	 */
	public void setSendDataMode(SendDataMode sendDataMode) {
		this.sendDataMode = sendDataMode;
	}

}
