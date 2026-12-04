package com.approok.core.type;

/** Identifies membership events for joins, departures, and reconnections. */
public enum TopologyChangeEventType {

	/** A new node joined the discovered topology. */
	NODE_JOINED("NODE_JOINED"), /** A node left the discovered topology. */ NODE_LEFT("NODE_LEFT"), /** A known node reconnected to the topology. */ NODE_RECONNECTED("NODE_RECONNECTED");;

	/** Shared lookup array. Treat its contents as read-only. */
	public static final TopologyChangeEventType[] VALUES = TopologyChangeEventType.values();

	/** Text label accepted by {@link #of(String)}. */
	public final String value;

	TopologyChangeEventType(String value) {
		this.value = value;
	}

	/**
	 * Looks up a membership event by its label, ignoring case.
	 * @param value label to look up
	 * @return the matching membership event
	 * @throws IllegalArgumentException if the label is null or unrecognized
	 */
	public static TopologyChangeEventType of(String value) {

		for (TopologyChangeEventType changeEventType : VALUES) {
			if (changeEventType.value.equalsIgnoreCase(value)) {
				return changeEventType;
			}
		}

		throw new IllegalArgumentException(
				"Could not find an appropriate TopologyChangeEventType for the value [" + value + "].");
	}
}
