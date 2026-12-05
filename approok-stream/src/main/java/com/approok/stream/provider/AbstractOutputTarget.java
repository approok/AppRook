package com.approok.stream.provider;

import java.util.concurrent.CancellationException;

import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.async.Promise;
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
	private Promise<T> initialization;
	private Promise<Void> closure;
	private volatile Handler<Throwable> transferObserver;
	private volatile Handler<ChainLink> writeObserver;
	private boolean chainManaged;

	/**
	 * Connects a chain to destination events that determine its outcome.
	 * @param endObserver internal observer of destination errors and explicit close requests
	 * @param localWriteObserver internal observer of successful local writes
	 */
	public final synchronized void observeTransfer(Handler<Throwable> endObserver, Handler<ChainLink> localWriteObserver) {
		if (endObserver != null) chainManaged = true;
		transferObserver = endObserver;
		writeObserver = localWriteObserver;
	}

	protected final void notifyLocalWrite(ChainLink link) {
		Handler<ChainLink> observer = writeObserver;
		if (observer != null) observer.handle(link);
	}

	protected final synchronized boolean isTrackedByChain() {
		return chainManaged;
	}

	protected final synchronized boolean isClosing() {
		return closure != null;
	}

	/** Returns the cleanup already started for this destination, if any. */
	public final synchronized Future<Void> closingFuture() {
		return closure;
	}

	protected final void notifyTransferEnd(Throwable cause) {
		Handler<Throwable> observer = transferObserver;
		if (observer != null) observer.handle(cause);
	}

	/** Starts opening once and lets a closing destination wait for an in-progress open. */
	protected final Future<T> initializeOnce(Handler<Promise<T>> open) {
		return Future.future(result -> {
			Promise<T> opening;
			boolean start;
			synchronized (this) {
				// Direct callers can reopen a destination after the previous use has ended.
				if (!chainManaged && closure != null && closure.succeeded()) {
					closure = null;
					initialization = null;
				}
				if (!chainManaged && initialization != null && initialization.failed()) initialization = null;
				start = closure == null && initialization == null;
				if (start) initialization = Promise.promise();
				opening = closure == null ? initialization : null;
			}
			if (opening == null) {
				result.tryFail(new IllegalStateException("Transfer target is closed"));
				return;
			}
			opening.onSuccess(result::tryComplete).onFailure(result::tryFail);
			if (start) runAction(open, opening);
		});
	}

	/** Shares one cleanup result with explicit close callers and the transfer owner. */
	protected final Future<Void> closeOnce(Handler<Promise<Void>> close) {
		return Future.future(result -> {
			Promise<T> opening;
			Promise<Void> closing;
			boolean start;
			synchronized (this) {
				start = closure == null;
				if (start) closure = Promise.promise();
				closing = closure;
				opening = initialization;
			}
			closing.onSuccess(result::tryComplete).onFailure(result::tryFail);
			if (!start) return;
			notifyTransferEnd(new CancellationException("Transfer target closed by caller"));
			if (opening == null) runAction(close, closing);
			else opening.onComplete(ignored -> runAction(close, closing));
		});
	}

	private static <R> void runAction(Handler<Promise<R>> action, Promise<R> result) {
		try {
			action.handle(result);
		} catch (Exception error) {
			result.tryFail(error);
		}
	}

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
