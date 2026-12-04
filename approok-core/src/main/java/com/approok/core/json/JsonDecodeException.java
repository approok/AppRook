package com.approok.core.json;

/**
 * Reports malformed JSON in object constructors and encoding failures from some array
 * operations. Check the method contract for the exception type used at that boundary.
 * @author muharrem ugurelli
 */
public class JsonDecodeException extends RuntimeException {
	private static final long serialVersionUID = 4155948712868363756L;

	/**
	 * Creates a failure with a diagnostic message.
	 * @param message explanation of the conversion failure
	 */
	public JsonDecodeException(String message) {
		super(message);
	}

	/**
	 * Creates a failure linked to the underlying cause.
	 * @param message explanation of the conversion failure
	 * @param cause originating failure
	 */
	public JsonDecodeException(String message, Throwable cause) {
		super(message, cause);
	}

	/** Creates a failure without a detail message. */
	public JsonDecodeException() {
	}
}
