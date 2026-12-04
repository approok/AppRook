package com.approok.stream.socket;

import com.approok.stream.provider.OutputTarget;

/** Transfer failure reported with the destination and byte progress at the point of failure. */
public class StreamTransferException extends Throwable {

	private static final long serialVersionUID = -6431713891142108276L;
	/** Size. */
	private final long size;
	/** Number of bytes transferred. */
	private final long transferred;
	/** Output target. */
	private final OutputTarget<?> outputTarget;

	/**
	 * Records a transfer failure with a message.
	 *
	 * @param message failure description
	 * @param outputTarget affected destination
	 * @param size total expected bytes
	 * @param transferred bytes reported as transferred
	 */
	public StreamTransferException(String message, OutputTarget<?> outputTarget, long size, long transferred) {
		super(message);
		this.outputTarget = outputTarget;
		this.size = size;
		this.transferred = transferred;
	}

	/**
	 * Records a transfer failure caused by another error.
	 *
	 * @param cause underlying failure
	 * @param outputTarget affected destination
	 * @param size total expected bytes
	 * @param transferred bytes reported as transferred
	 */
	public StreamTransferException(Throwable cause, OutputTarget<?> outputTarget, long size, long transferred) {
		super(cause);
		this.outputTarget = outputTarget;
		this.size = size;
		this.transferred = transferred;
	}

	/**
	 * Returns the total expected transfer size.
	 *
	 * @return expected bytes
	 */
	public long size() {
		return size;
	}

	/**
	 * Returns the progress captured at failure.
	 *
	 * @return transferred bytes
	 */
	public long transferred() {
		return transferred;
	}

	/**
	 * Returns the destination associated with the failure.
	 *
	 * @return target reference retained by this failure
	 */
	public OutputTarget<?> getOutputTarget() {
		return outputTarget;
	}

}
