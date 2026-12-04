package com.approok.stream.provider;

import com.approok.core.async.Handler;
import com.approok.stream.chain.ChainLink;
import com.approok.stream.type.OutputTargetStatus;

/**
 * Provides identifier, state and callback storage for output targets. Concrete targets
 * open, write and close the destination. A target begins in the {@code CREATED} state.
 *
 * @param <T> underlying destination type
 */
public abstract class AbstractOutputTarget<T> implements OutputTarget<T> {

	/** Identifier used to compare targets for equality. */
	protected final String id;
	private final String chainId;
	private volatile OutputTargetStatus status = OutputTargetStatus.CREATED;
	private long transferred;
	private final boolean decompress;
	private Handler<Throwable> onTransferException;
	private Handler<ChainLink> onChainLinkTransferComplated;

	/**
	 * Creates target metadata before the destination is opened.
	 *
	 * @param id non-null target identifier
	 * @param chainId transfer chain identifier
	 * @param decompress whether the concrete target should decompress chunks
	 */
	public AbstractOutputTarget(String id, String chainId, boolean decompress) {
		this.id = id;
		this.chainId = chainId;
		this.decompress = decompress;
	}

	@Override
	public String getId() {
		return id;
	}

	/**
	 * Compares targets by their identifiers.
	 *
	 * @param outputTarget candidate object
	 * @return whether the other object is an output target with the same identifier
	 */
	@SuppressWarnings("rawtypes")
	@Override
	public boolean equals(Object outputTarget) {
		if (outputTarget instanceof OutputTarget) {
			return ((OutputTarget) outputTarget).getId().equals(getId());
		}
		return false;
	}

	@Override
	public String toString() {
		return "[id=" + getId() + ", status=" + getStatus().toString() + ", type=" + getType() + "]";
	}

	/**
	 * Returns progress recorded by the transfer.
	 *
	 * @return transferred bytes
	 */
	public long getTransferred() {
		return transferred;
	}

	/**
	 * Updates the transfer progress counter.
	 *
	 * @param transferred new byte count
	 */
	public void setTransferred(long transferred) {
		this.transferred = transferred;
	}

	/**
	 * Returns whether chunk decompression was requested.
	 *
	 * @return configured decompression flag
	 */
	public boolean isDecompress() {
		return decompress;
	}

	@Override
	public OutputTargetStatus getStatus() {
		return status;
	}

	/**
	 * Updates the lifecycle state exposed by {@link #getStatus()}.
	 *
	 * @param outputTargetStatus current target state
	 */
	public void setStatus(OutputTargetStatus outputTargetStatus) {
		this.status = outputTargetStatus;
	}

	@Override
	public String getChainId() {
		return chainId;
	}

	@Override
	public Handler<Throwable> onTransferException() {
		return onTransferException;
	}

	@Override
	public void onTransferException(Handler<Throwable> onTransferException) {
		this.onTransferException = onTransferException;
	}

	@Override
	public Handler<ChainLink> onChainLinkTransferComplated() {
		return onChainLinkTransferComplated;
	}

	@Override
	public void onChainLinkTransferComplated(Handler<ChainLink> handler) {
		this.onChainLinkTransferComplated = handler;

	}

}
