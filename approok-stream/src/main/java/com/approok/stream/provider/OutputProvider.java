package com.approok.stream.provider;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import javax.crypto.SecretKey;
import javax.crypto.spec.IvParameterSpec;

import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.security.Cipher;
import com.approok.stream.chain.ChainLink;

/**
 * Coordinates the initialization, writes, and cleanup of transfer destinations. Extend
 * {@link AbstractOutputProvider} to reuse link tracking when adding a destination workflow. Use
 * the matching chain identifier and submit links in order.
 */
public interface OutputProvider {

	/**
	 * Creates an output provider from the supplied input.
	 *
	 * @param cipher cipher for this operation
	 * @param compress chunk compression setting
	 * @return the resulting output provider
	 */
	public static OutputProvider create(Cipher cipher, boolean compress) {
		return new OutputProviderImpl(cipher, compress);
	}

	/**
	 * Creates an output provider with the selected options and initial destinations.
	 *
	 * @param cipher optional cipher for the transfer
	 * @param compress whether to request compressed chunks
	 * @param targets initial output destinations
	 * @return provider for sending chain links
	 */
	public static OutputProvider create(Cipher cipher, boolean compress, OutputTarget<?>... targets) {
		OutputProviderImpl impl = new OutputProviderImpl(cipher, compress);
		impl.outputs = new ArrayList<>();
		impl.outputs.addAll(Arrays.asList(targets));
		return impl;
	}

	/**
	 * Returns the callback used when a link has finished transferring.
	 *
	 * @return installed callback, or {@code null} if unset
	 */
	public Handler<ChainLink> onChainLinkTransferComplated();
	
	/**
	 * Returns the callback used when the chain finishes transferring.
	 *
	 * @return installed callback, or {@code null} if unset
	 */
	public Handler<ChainLink> onChainTransferComplated();
	
	/**
	 * Registers the callback used when the chain finishes transferring.
	 *
	 * @param handler callback to receive the event
	 */
	public void  onChainTransferComplated(Handler<ChainLink> handler);

	/**
	 * Registers the callback used when a link has finished transferring.
	 *
	 * @param handler callback to receive the event
	 */
	public void onChainLinkTransferComplated(Handler<ChainLink> handler);

	/**
	 * Registers a destination for subsequent chain output.
	 *
	 * @param target destination to add
	 * @return the add output target result
	 */
	public OutputProvider addOutputTarget(OutputTarget<?> target);

	/**
	 * Removes the selected destination from subsequent output.
	 *
	 * @param remove destination to remove
	 * @return whether the operation succeeded
	 */
	public boolean removeOutputTarget(OutputTarget<?> remove);

	/**
	 * Writes one link to eligible ready targets and combines their outcomes.
	 * @param chainLink link to write
	 * @return future for completion of that link
	 */
	public Future<ChainLink> write(ChainLink chainLink);

	/**
	 * Initializes matching targets that have yet to open.
	 * @param chainId transfer identifier
	 * @return combined initialization outcome
	 */
	public Future<Void> initOutputs(String chainId);

	/**
	 * Closes ready targets matching the final link's chain identifier.
	 * @param chainLink link identifying the transfer
	 * @return combined close outcome
	 */
	public Future<Void> close(ChainLink chainLink);

	/**
	 * Returns the destinations used for chain writes.
	 *
	 * @return registered output targets
	 */
	public List<OutputTarget<?>> getOutputs();

	/**
	 * Returns the callback used when the provider reports a transfer failure.
	 *
	 * @return installed callback, or {@code null} if unset
	 */
	public Handler<Throwable> onExceptionCaught();

	/**
	 * Registers the callback used when the provider reports a transfer failure.
	 *
	 * @param handler callback to receive the event
	 */
	public void onExceptionCaught(Handler<Throwable> handler);

	/** {@return the cipher} */
	public Cipher getCipher();

	/**
	 * Sets the cipher.
	 *
	 * @param cipher new cipher
	 */
	public void setCipher(Cipher cipher);

	/** {@return the session key} */
	public SecretKey getSessionKey();

	/**
	 * Sets the session key.
	 *
	 * @param sessionKey new session key
	 */
	public void setSessionKey(SecretKey sessionKey);

	/** {@return whether the operation succeeded} */
	boolean useCompress();

	/**
	 * Sets the use compress.
	 *
	 * @param useCompress new use compress
	 */
	void setUseCompress(boolean useCompress);

	/** {@return the session iv} */
	IvParameterSpec getSessionIv();

	/**
	 * Sets the session iv.
	 *
	 * @param sessionIv new session iv
	 */
	void setSessionIv(IvParameterSpec sessionIv);
}
