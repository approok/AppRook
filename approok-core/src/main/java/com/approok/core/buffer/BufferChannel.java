package com.approok.core.buffer;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Adapts a supplied NIO buffer for position-based channel consumers. The view shares
 * the original buffer's contents and maintains a separate position counter. Use a single
 * caller to manage the channel and backing buffer together.
 */
public class BufferChannel implements SeekableByteChannel {

	/** Buffer. */
	protected ByteBuffer buffer;

	/** Open. */
	protected AtomicBoolean open = new AtomicBoolean();
	/** Position. */
	protected AtomicLong position = new AtomicLong(0);

	/**
	 * Creates a view retaining the supplied buffer by reference.
	 * @param buffer backing NIO buffer
	 */
	public BufferChannel(ByteBuffer buffer) {
		this.buffer=buffer;
	}

	/** {@return the adapter's open flag, initially false} */
	@Override
	public boolean isOpen() {
		return open.get();
	}

	/**
	 * Clears the backing buffer's position and limit and clears the open flag.
	 * @throws IOException declared by the channel interface
	 */
	@Override
	public void close() throws IOException {
		open.set(false);
		buffer.clear();
	}

	@Override
	public int read(ByteBuffer dst) throws IOException {
		int readSize = (int) (buffer.capacity() - position.get() >= dst.capacity() ? dst.capacity() : buffer.capacity() - position.get());
		if (readSize > 0) {
			byte[] tempBuff= new byte[readSize];
			buffer.get(tempBuff);
			dst.put(0,tempBuff );
			dst.position(readSize);
			position.set(position.get()+readSize);
		}
		return readSize;
	}

	@Override
	public int write(ByteBuffer src) throws IOException {
		buffer.put(src.array(), 0, src.capacity());
		return src.capacity();
	}

	@Override
	public long position() throws IOException {
		return position.get();
	}

	/**
	 * Stores a logical position without moving the backing buffer's cursor.
	 * @param newPosition logical byte position
	 * @return this channel
	 * @throws IOException declared by the channel interface
	 */
	@Override
	public SeekableByteChannel position(long newPosition) throws IOException {
		this.position.set(newPosition);
		return this;
	}

	@Override
	public long size() throws IOException {
		return buffer.capacity();
	}

	@Override
	public SeekableByteChannel truncate(long size) throws IOException {
		buffer.clear();
		return this;
	}
	


}
