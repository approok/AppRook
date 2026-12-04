package com.approok.stream.provider;

import java.io.IOException;
import java.nio.channels.ClosedChannelException;

import com.approok.core.async.Promise;
import com.approok.core.buffer.Buffer;

/**
 * Provides chunks for a transfer. Call {@link #readNextBuffer()} before consuming
 * {@link #buffer()} , then close the source when finished. Extend {@link AbstractInputSource} to
 * reuse progress tracking and chunk sizing for another input channel.
 *
 * @param <T> underlying channel type
 */
public interface InputSource<T> {

	/** Default maximum input chunk size, in bytes. */
	public static final int DEFAULT_READ_BUFFER_SIZE = 1024 * 10;

	/**
	 * Returns the identifier that associates this source with a transfer.
	 *
	 * @return source identifier
	 */
	public String getId();

	/** {@return true if a chunk was read and is available through {@link #buffer()}} */
	public boolean readNextBuffer();

	/**
	 * Returns the backing channel used for reads.
	 *
	 * @return backing channel
	 */
	public T getChannel();

	/** {@return the outcome of closing the source} */
	public Promise<Void> close();

	/** {@return the current chunk after a successful read} */
	public Buffer buffer();

	/**
	 * Rewinds the input so the next successful read starts at byte zero.
	 *
	 * @throws IOException if the underlying channel cannot be repositioned
	 */
	public void resetInput() throws IOException;

	/**
	 * Returns the current byte offset in the source channel.
	 *
	 * @return current byte position
	 * @throws IOException if querying the channel fails
	 */
	public long inputPosition() throws IOException;

	/**
	 * Checks whether reads have reached the end of the input.
	 *
	 * @return whether the channel position indicates completion
	 * @throws IOException if querying the channel fails
	 */
	public boolean inputReadComplated() throws IOException;

	/**
	 * Returns the input size before any per-chunk compression.
	 *
	 * @return source length in bytes
	 * @throws IOException if querying the channel fails
	 */
	public long getInputSize()  throws IOException;
}
