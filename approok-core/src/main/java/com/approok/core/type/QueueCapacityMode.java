package com.approok.core.type;

/** Defines which queue entries are retained when the configured capacity is reached. */
public enum QueueCapacityMode {
	/** Accepts the new entry and evicts the oldest if necessary. */
	ACCEPT_NEW("ACCEPT_NEW"), 
	/** Rejects the new entry when the queue is full. */
	HOLD_EXISTING("HOLD_EXISTING"), 
	/** Clears existing entries before accepting a new entry when full. */
	CLEAR_ALL("CLEAR_ALL");
	
	/** Shared lookup array. Treat its contents as read-only. */
	public static final QueueCapacityMode[] VALUES = QueueCapacityMode.values();

	/** Text label accepted by {@link #of(String)}. */
	public final String value;

	QueueCapacityMode(String value) {
		this.value = value;
	}

	/**
	 * Looks up a overflow policy by its label, ignoring case.
	 * @param value label to look up
	 * @return the matching overflow policy
	 * @throws IllegalArgumentException if the label is null or unrecognized
	 */
	public static QueueCapacityMode of(String value) {
		
		for (QueueCapacityMode queueSizeMode : VALUES) {
			if (queueSizeMode.value.equalsIgnoreCase(value)) {
				return queueSizeMode;
			}
		}

		throw new IllegalArgumentException("Could not find an appropriate QueueCapacityMode for the value [" + value + "].");
	}

}
