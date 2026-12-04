package com.approok.stream.chain;

import java.io.Serializable;

import com.approok.core.Context;
import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;
import com.approok.core.json.JsonObject;
import com.approok.core.message.TCPMessage;
import com.approok.stream.provider.OutputProvider;
import com.approok.stream.type.ChainType;
import com.approok.stream.type.SendDataMode;

/**
 * A mutable transfer source divided into links. Configure its output provider and
 * callbacks before sending. Source progress measures input bytes read.
 */
public interface Chain extends Serializable {

	/** Default compress chain payload. */
	public static final boolean DEFAULT_COMPRESS_CHAIN_PAYLOAD = true;
	/** Default send data mode. */
	public static final SendDataMode DEFAULT_SEND_DATA_MODE = SendDataMode.FIRST_PART;

	/** {@return the type} */
	public ChainType getType();

	/** {@return the identifier} */
	public String getId();

	/**
	 * Returns the callback used when a link has finished transferring.
	 *
	 * @return installed callback, or {@code null} if unset
	 */
	public Handler<ChainLink> onChainLinkTransferComplated();

	/**
	 * Registers the callback used when a link has finished transferring.
	 *
	 * @param event callback to receive the event
	 */
	public void onChainLinkTransferComplated(Handler<ChainLink> event);

	/**
	 * Returns the callback used when a link transfer fails.
	 *
	 * @return installed callback, or {@code null} if unset
	 */
	public Handler<ChainLink> onChainLinkTransferException();

	/**
	 * Registers the link error callback. A managed single-target send reports its terminal failure
	 * or cancellation here after cleanup.
	 *
	 * @param event callback to receive the event
	 */
	public void onChainLinkTransferException(Handler<ChainLink> event);

	/**
	 * Returns the callback used when the chain finishes transferring.
	 *
	 * @return installed callback, or {@code null} if unset
	 */
	public Handler<ChainLink> onChainTransferComplated();

	/**
	 * Registers the completion callback. A managed single-target send reports success after its
	 * last local write or final remote acknowledgement and successful local cleanup.
	 *
	 * @param event callback to receive the event
	 */
	public void onChainTransferComplated(Handler<ChainLink> event);

	/** {@return the link message received result} */
	public Handler<TCPMessage> linkMessageReceived();

	/**
	 * Get the chain completion rate
	 * 
	 * @return percentage of completion (%)
	 */
	public double getCompletionRate();

	/**
	 * Is chain completed
	 * 
	 * @return true, if the input completely read
	 */
	public boolean isComplated();

	/** {@return the stored payload} */
	public Buffer getStoredPayload();

	/**
	 * Sets the stored payload.
	 *
	 * @param storedPayload new stored payload
	 */
	public void setStoredPayload(Buffer storedPayload);

	
	/** Starts transfer to the configured output provider. */
	public void send();

	/** {@return the next link, or null when the source supplies no more data} */
	public ChainLink nextChainLink();

	
	/** {@return the total source length in bytes} */
	public long getChainSize();

	/** {@return the number of source bytes consumed} */
	public long getPosition();

	/** {@return transfer metadata as JSON} */
	public JsonObject toJson();

	/** {@return the hosting AppRook context} */
	public Context getContext();

	/**
	 * Sets the hosting AppRook context.
	 *
	 * @param context hosting AppRook context
	 */
	public void setContext(Context context);

	/** Closes the transfer's input source. */
	public void close();

	/** {@return the data} */
	public JsonObject getData();

	/**
	 * Sets the data.
	 *
	 * @param data new data
	 */
	public void setData(JsonObject data);

	/** {@return the output provider} */
	OutputProvider getOutputProvider();

	/**
	 * Associates the output provider used to initialize targets and send links.
	 * @param outputProvider provider for this transfer
	 */
	void setOutputProvider(OutputProvider outputProvider);
}
