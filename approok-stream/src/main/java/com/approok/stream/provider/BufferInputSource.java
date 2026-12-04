package com.approok.stream.provider;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;

import com.approok.core.async.Promise;
import com.approok.core.buffer.Buffer;
import com.approok.core.buffer.BufferChannel;
import com.approok.core.utils.UtilCompress;

/**
 * Reads chunks from a {@link BufferChannel}, optionally compressing each chunk independently.
 * Call {@link #readNextBuffer()} before reading {@link #buffer()}. Close the source after use,
 * which also closes its backing channel.
 */
public class BufferInputSource extends AbstractInputSource<BufferChannel> {

	private final BufferChannel channel;
	private ByteBuffer buffer;
	
	/**
	 * Wraps the provided channel, starting at its current position.
	 *
	 * @param channel channel used for input and closed with this source
	 * @param compress whether each successful chunk is compressed
	 */
	public BufferInputSource(BufferChannel channel, boolean compress) {
		super(compress);
		this.channel=channel;
	}

	/**
	 * Reads at most the configured chunk capacity from the channel's current position.
	 *
	 * @return whether a new chunk is available, with false for end of input, a closed channel or a read failure
	 */
	@Override
	public boolean readNextBuffer() {
		try {
			long tempSize = getInputBufferSize() > channel.size() ? channel.size() : getInputBufferSize();
			tempSize = Math.min(channel.size() - channel.position(), tempSize);
			ByteBuffer tempBuff = ByteBuffer.allocate((int) tempSize);
			if (channel.read(tempBuff) > 0) {
				if (compress()) {
					byte[] filled = new byte[tempBuff.position()];
					tempBuff.get(0, filled, 0, filled.length);
					filled = UtilCompress.compress(filled);
					buffer = ByteBuffer.allocate(filled.length);
					buffer.put(filled);
					filled = null;
					tempBuff.clear();
					return true;
				} else {
					byte[] filled = new byte[tempBuff.position()];
					tempBuff.get(0, filled, 0, filled.length);
					buffer = ByteBuffer.allocate(filled.length);
					buffer.put(filled);
					tempBuff.clear();
					return true;
				}
			} else {
				return false;
			}
		} catch (ClosedChannelException e) {
			return false;
		} catch (Exception e) {
			e.printStackTrace(); 
			return false;
		}
	}

	@Override
	public BufferChannel getChannel() {
		return channel;
	}

	@Override
	public Promise<Void> close() {
		Promise<Void> promise = Promise.promise();
		try {
			channel.close();
			promise.complete();
		} catch (IOException e) {
			e.printStackTrace();
			promise.fail(e);
		}
		return promise;
	}

	/**
	 * Wraps the most recently read chunk in an AppRook buffer. Call after a successful read.
	 * The caller owns the returned wrapper and must release it after use.
	 *
	 * @return current chunk buffer
	 */
	@Override
	public Buffer buffer() {
		return Buffer.buffer(buffer.array());
	}

	@Override
	public void resetInput() throws IOException {
		getChannel().position(0);		
	}

	@Override
	public long inputPosition() throws IOException {
		return getChannel().position();
	}

	@Override
	public boolean inputReadComplated() throws IOException {
		return getChannel().position()==getInputSize();
	}

	@Override
	public long getInputSize() throws IOException {
		return getChannel().size();
	}



}
