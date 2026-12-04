package com.approok.stream.provider;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.FileChannel;
import java.nio.file.Path;

import com.approok.core.async.Promise;
import com.approok.core.buffer.Buffer;
import com.approok.core.utils.UtilCompress;
import com.approok.stream.chain.FileChain;

/**
 * Reads consecutive chunks from a file through its owned channel. An optional offset
 * is applied on the first read. A chunk buffer returned to a caller is independently
 * allocated and must be released by that caller.
 */
public class FileInputSource extends AbstractInputSource<FileChannel> {

	private final FileChannel channel;
	private final Path path;
	private final long readOffset;
	private ByteBuffer buffer;
	private RandomAccessFile file;

	/**
	 * Opens a read-only file source.
	 * @param file source path
	 * @param compress whether to compress read chunks
	 * @throws FileNotFoundException if the file cannot be opened
	 */
	public FileInputSource(Path file, boolean compress) throws FileNotFoundException {
		super(compress);
		this.path = file;
		this.readOffset = 0;
		this.file = new RandomAccessFile(file.toFile(), "r");
		channel = this.file.getChannel();
	}

	/**
	 * Opens a read-only file source.
	 * @param id source identifier
	 * @param file source path
	 * @param compress whether to compress read chunks
	 * @throws FileNotFoundException if the file cannot be opened
	 */
	public FileInputSource(String id, Path file, boolean compress) throws FileNotFoundException {
		super(id, compress);
		this.path = file;
		this.readOffset = 0;
		this.file = new RandomAccessFile(file.toFile(), "r");
		channel = this.file.getChannel();
	}

	/**
	 * Opens a read-only file source.
	 * @param id source identifier
	 * @param file source path
	 * @param compress whether to compress read chunks
	 * @param readOffset starting byte offset applied on the first read
	 * @throws FileNotFoundException if the file cannot be opened
	 */
	public FileInputSource(String id, Path file, boolean compress, long readOffset) throws FileNotFoundException {
		super(id, compress);
		this.path = file;
		this.readOffset = readOffset;
		this.file = new RandomAccessFile(file.toFile(), "r");
		channel = this.file.getChannel();
	}

	/**
	 * Opens the file described by a chain and copies its read and compression settings.
	 * @param chain transfer configuration
	 * @return source owning the open file channel
	 * @throws FileNotFoundException if the source file cannot be opened
	 */
	public static FileInputSource from(FileChain chain) throws FileNotFoundException {
		FileInputSource inputSource = new FileInputSource(chain.getFile(), chain.getOutputProvider().useCompress());
		inputSource.setInputBufferSize(chain.getBufferSize());
		return inputSource;
	}

	/**
	 * Reads the next chunk, optionally applying compression. End of input or a read
	 * failure yields false.
	 * @return whether a new buffer is available
	 */
	@Override
	public boolean readNextBuffer() {
		try {
			if (readOffset > 0 && channel.position() == 0) {
				channel.position(readOffset);
			}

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
	public FileChannel getChannel() {
		return channel;
	}

	/**
	 * Closes the channel and file immediately.
	 * @return the result of closing the source
	 */
	@Override
	public Promise<Void> close() {
		Promise<Void> promise = Promise.promise();
		try {
			channel.close();
			file.close();
			promise.complete();
		} catch (IOException e) {
			e.printStackTrace();
			promise.fail(e);
		}
		return promise;
	}

	/** {@return the path} */
	public Path getFile() {
		return path;
	}

	/** {@return the read offset} */
	public long getReadOffset() {
		return readOffset;
	}

	/** {@return a caller-owned buffer containing a copy of the most recently read chunk} */
	@Override
	public Buffer buffer() {
		return Buffer.buffer(this.buffer.array());
	}

	@Override
	public void resetInput() throws IOException {
		channel.position(0);
		buffer = null;
	}

	@Override
	public long inputPosition() throws IOException {
		return channel.position();
	}

	@Override
	public boolean inputReadComplated() throws IOException {
		return inputPosition() >= channel.size();
	}

	@Override
	public long getInputSize() throws IOException {
		return channel.size();
	}

}
