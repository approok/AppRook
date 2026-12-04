package com.approok.core.type;

/**
 * Tracks the lifecycle of work held in a queue. The enum constant names can be recovered
 * from stored text with {@link #valueOf(String)}.
 */
public enum QueueEntryStatus {

	/** Entry awaiting its first processing attempt. */
	NEW("NEW"), /** Entry currently being processed. */ IN_PROCESS("IN_PROCESS"), /** Entry whose work completed successfully. */ FINISHED("FINISHED"), /** Entry whose processing failed. */ FAILED("FAILED");

	/** Shared lookup array. Treat its contents as read-only. */
	public static final QueueEntryStatus[] VALUES = QueueEntryStatus.values();

	/** Canonical label for this state. */
	public final String value;

	QueueEntryStatus(String value) {
		this.value = value;
	}

	/**
	 * Finds a state by identity of its canonical label string. Use {@link #valueOf(String)}
	 * when interpreting text from an external source.
	 * @param value canonical label reference
	 * @return the state whose stored label is the same reference
	 * @throws IllegalArgumentException if no label reference matches
	 */
	public static QueueEntryStatus of(String value) {

		for (QueueEntryStatus queueStatus : VALUES) {
			if (queueStatus.value == value) {
				return queueStatus;
			}
		}

		throw new IllegalArgumentException("Could not find an appropriate QueueStatus for the value [" + value + "].");
	}

}
