package com.approok.stream.chain;

import java.nio.ByteBuffer;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.approok.core.Context;
import com.approok.core.buffer.Buffer;
import com.approok.core.buffer.BufferChannel;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.utils.AppRookUUID;
import com.approok.stream.provider.BufferInputSource;
import com.approok.stream.provider.OutputProvider;
import com.approok.stream.type.ChainType;

/**
 * Transfer from a mutable, array-backed byte buffer. Keep the input and its cursor
 * under the chain's control while sending.
 */
public class BufferChain extends AbstractChain {

	private static final long serialVersionUID = 1869247590973252951L;
	/** Default message buffer size. */
	protected static final int DEFAULT_MESSAGE_BUFFER_SIZE = 1024 * 1024 * 3;

	/** Buffer input source. */
	@JsonIgnore
	private BufferInputSource bufferInputSource;

	/** Creates a buffer chain with default field values. */
	public BufferChain() {
		super(null, null);
	}

	/**
	 * Creates a buffer chain with the supplied hosting AppRook context and output provider.
	 *
	 * @param context hosting AppRook context
	 * @param outputProvider output provider for this operation
	 */
	public BufferChain(Context context, OutputProvider outputProvider) {
		super(context, outputProvider);
	}

	/**
	 * Wraps a heap buffer and records its backing array length as the transfer size.
	 * @param context application runtime
	 * @param outputProvider provider supplying compression and destinations
	 * @param buffer array-backed source buffer
	 * @param messageBufferSize configured link size in bytes
	 * @return configured buffer chain
	 * @throws Exception if the source cannot be initialized
	 */
	public static BufferChain create(Context context, OutputProvider outputProvider, ByteBuffer buffer, int messageBufferSize) throws Exception {
		try {
			BufferChain chain = new BufferChain(context, outputProvider);
			chain.setId(AppRookUUID.timeBasedUUID().toString());
			chain.setBufferInputSource(new BufferInputSource(new BufferChannel(buffer), outputProvider.useCompress()));
			chain.setChainSize(buffer.array().length);
			chain.setBufferSize(messageBufferSize);
			return chain;
		} catch (Exception e) {
			throw e;
		}
	}

	@Override
	public ChainLink nextChainLink() {
		try {
			if (bufferInputSource.readNextBuffer()) {
				setComplated(bufferInputSource.inputReadComplated());
				setPosition(bufferInputSource.inputPosition());
				Buffer payload = bufferInputSource.buffer();
				try {
					return createLink(payload);
				} finally {
					payload.release();
				}
			}
			rememberReadFailure(bufferInputSource.lastReadFailure());
			return null;
		} catch (Exception e) {
			rememberReadFailure(e);
			return null;
		}
	}

	/**
	 * Creates a buffer chain from the supplied JSON.
	 *
	 * @param json JSON object containing the input fields
	 * @return the resulting buffer chain
	 */
	public static BufferChain fromJson(JsonObject json) {
		return Json.decodeValue(json.encode(), BufferChain.class);
	}

	@Override
	public void close() {
		if (bufferInputSource != null) closeSource(bufferInputSource::close);
	}

	@Override
	public ChainType getType() {
		return ChainType.BUFFER;
	}

	/** {@return the buffer input source} */
	public BufferInputSource getBufferInputSource() {
		return bufferInputSource;
	}

	/**
	 * Sets the buffer input source.
	 *
	 * @param bufferInputSource new buffer input source
	 */
	public void setBufferInputSource(BufferInputSource bufferInputSource) {
		this.bufferInputSource = bufferInputSource;
		resetSourceClosure();
	}

}
