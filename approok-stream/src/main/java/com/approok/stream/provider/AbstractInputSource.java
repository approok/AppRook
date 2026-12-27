package com.approok.stream.provider;

import com.approok.core.utils.AppRookUUID;

/**
 * Common identity, transfer progress and chunk configuration for input sources.
 * Subclasses implement channel reads and closure. Configure the chunk capacity before reading.
 *
 * @param <T> underlying channel type
 */
public abstract class AbstractInputSource<T> implements InputSource<T> {

	/** Source identifier assigned at construction. */
	protected final String id;
	private long transferred;
	private final boolean compress;
	protected Exception readFailure;
	private int inputBufferSize = InputSource.DEFAULT_READ_BUFFER_SIZE;

	/**
	 * Creates a source with a generated time-based identifier.
	 *
	 * @param compress whether chunks should be encoded in compressed form by the source
	 */
	public AbstractInputSource( boolean compress) {
		this.id = AppRookUUID.timeBasedUUID().toString();
		this.compress = compress;
	}

	/**
	 * Creates a source with a caller-supplied identifier.
	 *
	 * @param id source identifier
	 * @param compress whether to compress chunks
	 */
	public AbstractInputSource(String id, boolean compress) {
		this.id = id;
		this.compress = compress;
	}

	/** Returns the cause of the most recent unsuccessful read, or null at EOF. */
	public final Exception lastReadFailure() {
		return readFailure;
	}

	@Override
	public String getId() {
		return id;
	}

	/**
	 * Returns the configured chunk compression flag.
	 *
	 * @return whether to request compression from the source
	 */
	public boolean compress() {
		return compress;
	}

	/**
	 * Returns transfer progress recorded by the caller.
	 *
	 * @return number of bytes recorded as transferred
	 */
	public long getTransferred() {
		return transferred;
	}

	/**
	 * Records transfer progress independently of the input channel position.
	 *
	 * @param transferred number of bytes to record
	 */
	public void setTransferred(long transferred) {
		this.transferred = transferred;
	}

	/**
	 * Returns the configured maximum read chunk size.
	 *
	 * @return read capacity in bytes
	 */
	public int getInputBufferSize() {
		return inputBufferSize;
	}

	/**
	 * Changes the maximum size of later reads. Supply a positive value so a read can make progress.
	 *
	 * @param inputBufferSize read capacity in bytes
	 */
	public void setInputBufferSize(int inputBufferSize) {
		this.inputBufferSize = inputBufferSize;
	}

}
