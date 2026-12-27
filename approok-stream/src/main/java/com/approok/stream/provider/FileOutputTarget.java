package com.approok.stream.provider;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.file.Path;

import com.approok.core.async.Future;
import com.approok.core.buffer.Buffer;
import com.approok.core.utils.AppRookUUID;
import com.approok.stream.chain.ChainLink;
import com.approok.stream.type.OutputTargetStatus;
import com.approok.stream.type.OutputType;

/**
 * Writes link payloads to a single file. The target opens its file during initialization
 * and closes it when the provider finalizes the transfer.
 */
public class FileOutputTarget extends AbstractOutputTarget<FileChannel> {

	private final Path file;
	private FileChannel channel;
	/** Out file. */
	protected RandomAccessFile outFile;


	/**
	 * Configures the path and chain identity. Opening is deferred until initialization.
	 * @param file destination path
	 * @param chainId identifier of the transfer that owns this target
	 * @param decompress target decompression setting
	 */
	public FileOutputTarget(Path file,String chainId, boolean decompress) {
		super(AppRookUUID.timeBasedUUID().toString(),chainId, decompress);
		this.file = file;
	}

	@Override
	public OutputType getType() {
		return OutputType.FILE;
	}

	@Override
	public FileChannel getChannel() {
		return channel;
	}

	@Override
	public Future<FileChannel> init() {
		return initializeOnce(promise -> {
			try {
				this.outFile = new RandomAccessFile(getFile().toFile(), "rw");
				this.channel = outFile.getChannel();
				this.setStatus(OutputTargetStatus.READY);
				promise.complete(this.channel);
			} catch (Exception e) {
				e.printStackTrace();
				this.setStatus(OutputTargetStatus.FAILED);
				promise.fail(e);
			}

		});

	}

    @Override
    public Future<Void> write(ChainLink chainLink) {
        return Future.future(promise -> {
            promise.onSuccess(ignored -> {
                if (onChainLinkTransferComplated() != null)
                    onChainLinkTransferComplated().handle(chainLink);
            });
            try {
                if (isClosing()) throw new IOException("Stream file target is closed");
                if (isTrackedByChain() && chainLink.getChainSize() == 0) channel.truncate(0);
                Buffer buffer = chainLink.getPayload();
                try {
                    java.nio.ByteBuffer bytes = buffer.byteBuf().nioBuffer();
                    while (bytes.hasRemaining()) channel.write(bytes);
                } finally { buffer.release(); }
                notifyLocalWrite(chainLink);
                promise.tryComplete();
            } catch (Exception error) {
                setStatus(OutputTargetStatus.FAILED);
                promise.tryFail(error);
            }
        });
    }

	@Override
	public Future<Void> close() {
		return closeOnce(promise -> {
			try {
				// Closing the RandomAccessFile closes its associated FileChannel.
				if (outFile != null) outFile.close();
				promise.complete();
			} catch (IOException e) {
				promise.fail(e);
			}
		});
	}

	/** {@return the file} */
	public Path getFile() {
		return file;
	}

}
