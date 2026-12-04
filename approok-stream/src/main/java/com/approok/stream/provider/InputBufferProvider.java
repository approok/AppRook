package com.approok.stream.provider;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.zip.DataFormatException;

import com.approok.core.utils.UtilCompress;

/**
 * Legacy adapter storing a byte buffer and a current chunk. For sequential byte
 * reads, use the {@link BufferInputSource} used by buffer chains.
 */
public class InputBufferProvider {

	/** Creates an input buffer provider with default field values. */
	public InputBufferProvider() {
	}

	/** Default requested chunk size in bytes. */
	public static final int DEFALUT_INPUT_BUFFER_SIZE = 1048576;

	/** Whether chunk compression defaults to enabled. */
	public static final boolean DEFALUT_COMPRESS_BUFFER = true;

	private ByteBuffer inputBuffer;

	private ByteBuffer currentBuffer;

	private int inputBufferSize = DEFALUT_INPUT_BUFFER_SIZE;
	private boolean compressInput = DEFALUT_COMPRESS_BUFFER;

	/**
	 * Wraps the supplied input buffer by reference.
	 * @param buffer source buffer
	 * @return the configured adapter
	 */
	public static InputBufferProvider create(ByteBuffer buffer) {

		InputBufferProvider worker = new InputBufferProvider();
		worker.inputBuffer = buffer;
		return worker;

	}

	/**
	 * Builds a chunk sized from the source's remaining capacity. The current implementation
	 * allocates the chunk without consuming source bytes.
	 * @return true if a chunk was allocated
	 * @throws IOException if compression fails
	 */
	public boolean readNextBuffer() throws IOException {
		try {

			int allocateSize = inputBuffer.remaining() > getInputBufferSize() ? inputBufferSize
					: inputBuffer.remaining();
			byte[] tempBuffer = new byte[allocateSize];

			if (inputBuffer.remaining() > 0) {

				if (isCompressInput()) {
					byte[] compressed = UtilCompress.compress(tempBuffer);
					currentBuffer = ByteBuffer.wrap(compressed);
				} else {
					currentBuffer = ByteBuffer.wrap(tempBuffer);
				}
				return true;
			} else {
				return false;
			}
		} catch (IOException e) {
			throw e;
		} catch (Exception e) {
			throw e;
		}
	}

	/**
	 * Reset the input buffer
	 * <p>
	 * The reading process is set to the beginning of the input buffer
	 * <p>
	 * The Current input buffer will be purge {@link #currentBuffer}
	 */
	public void resetInput() {
		inputBuffer.position(0);
		currentBuffer.clear();
	}

	/**
	 * Get the input file buffer position
	 * 
	 * @return
	 *         <p>
	 *         When any exception accrued return -1
	 * 
	 * @throws NullPointerException - if the input not initialized or invalid
	 * 
	 */
	public long inputPosition() throws NullPointerException {
		try {
			return inputBuffer.position();
		} catch (NullPointerException e) {
			return -1;
		}
	}

	/**
	 * Get the operation state of reading from the input buffer
	 * 
	 * @return
	 *         <p>
	 *         When any exception accrued return false
	 * 
	 * @throws NullPointerException - if the input not initialized or invalid
	 */
	public boolean inputReadComplated() throws NullPointerException {
		try {
			return inputBuffer.remaining() == 0;
		} catch (NullPointerException e) {
			return false;
		}
	}

	/**
	 * Get the input buffer size
	 * 
	 * @return
	 *         <p>
	 *         When any exception accrued return -1
	 * 
	 * @throws NullPointerException - if the input not initialized or invalid
	 * 
	 */
	public long getInputSize() throws NullPointerException {
		try {
			return inputBuffer.array().length;
		} catch (NullPointerException e) {
			throw e;
		}
	}

	/**
	 * Get the current part of the input buffer
	 *
	 * @return the current buffer
	 */
	public ByteBuffer buffer() {
		return currentBuffer;
	}

	/** {@return the read chunk capacity in bytes} */
	public int getInputBufferSize() {
		return inputBufferSize;
	}

	/**
	 * Sets the read chunk capacity in bytes.
	 *
	 * @param inputBufferSize read chunk capacity in bytes
	 */
	public void setInputBufferSize(int inputBufferSize) {
		this.inputBufferSize = inputBufferSize;
	}

	/** {@return whether compress input is set} */
	public boolean isCompressInput() {
		return compressInput;
	}

	/**
	 * Sets the compress input.
	 *
	 * @param compressInput new compress input
	 */
	public void setCompressInput(boolean compressInput) {
		this.compressInput = compressInput;
	}

	/** {@return the input buffer} */
	public ByteBuffer inputBuffer() {
		return inputBuffer;
	}

}
