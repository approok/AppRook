package com.approok.core.json;

/**
 * Reports JSON conversion failures from the codec and object wrappers. The typed
 * {@link Json#decodeValue(String, Class)} path also wraps mapping failures in this type.
 * @author muharrem ugurelli
 */
public class JsonEncodeException extends RuntimeException {
	private static final long serialVersionUID = 4155948712868363756L;

	/**
	 * Creates a failure with a diagnostic message.
	 * @param message explanation of the conversion failure
	 */
	public JsonEncodeException(String message) {
		super(message);
	}

	/**
	 * Creates a failure linked to the underlying cause.
	 * @param message explanation of the conversion failure
	 * @param cause originating failure
	 */
	public JsonEncodeException(String message, Throwable cause) {
		super(message, cause);
	}

	/** Creates a failure without a detail message. */
	public JsonEncodeException() {
	}
}
