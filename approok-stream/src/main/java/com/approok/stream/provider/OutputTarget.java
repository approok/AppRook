package com.approok.stream.provider;

import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.stream.chain.ChainLink;
import com.approok.stream.type.OutputTargetStatus;
import com.approok.stream.type.OutputType;

/**
 * Receives the links written by a transfer. Initialize it before writing and close it after the
 * last link. To support a different destination, extend {@link AbstractOutputTarget} or implement
 * this interface and report outcomes through the returned futures.
 *
 * @param <T> destination channel type
 */
public interface OutputTarget<T> {

	/** Default write buffer size. */
	public static final int DEFAULT_WRITE_BUFFER_SIZE = 1024 * 10;

	/** {@return the identifier} */
	public String getId();

	/**
	 * Prepares the destination.
	 * @return future yielding the writable channel
	 * @throws Exception if initialization cannot be scheduled
	 */
	public Future<T> init() throws Exception;

	/**
	 * Submits one link to the destination.
	 * @param chainLink link containing the next payload
	 * @return future for writing the payload
	 */
	public Future<Void> write(ChainLink chainLink);

	/**
	 * Returns the channel representing this destination.
	 *
	 * @return underlying destination channel
	 */
	public T getChannel();

	/**
	 * Closes the destination. Starting this operation on an active built-in target requests
	 * cancellation of its managed send until the last write or final acknowledgement is accepted.
	 * @return the destination cleanup outcome
	 */
	public Future<Void> close();

	/**
	 * Returns the representation of the output destination.
	 *
	 * @return target type
	 */
	public OutputType getType();

	/**
	 * Returns the current target lifecycle state.
	 *
	 * @return reported target state
	 */
	public OutputTargetStatus getStatus();

	/** {@return the default write buffer size} */
	default int getWriteBufferSize() {
		return DEFAULT_WRITE_BUFFER_SIZE;
	}

	/** {@return the transfer chain identifier} */
	public String getChainId();

	/**
	 * Returns the callback used when the target reports a transfer failure.
	 *
	 * @return installed callback, or {@code null} if unset
	 */
	public Handler<Throwable> onTransferException();

	/**
	 * Registers the callback used when the target reports a transfer failure.
	 *
	 * @param onTransferException callback to receive the event
	 */
	public void onTransferException(Handler<Throwable> onTransferException);
	
	/**
	 * Returns the callback used when a link has finished transferring.
	 *
	 * @return installed callback, or {@code null} if unset
	 */
	public Handler<ChainLink> onChainLinkTransferComplated();

	/**
	 * Registers the callback used when a link has finished transferring.
	 *
	 * @param handler callback to receive the event
	 */
	public void onChainLinkTransferComplated(Handler<ChainLink> handler);

}
