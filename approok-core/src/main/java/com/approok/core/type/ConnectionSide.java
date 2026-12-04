package com.approok.core.type;


/** Identifies whether a socket connection was opened by the client or accepted by the server. */
public enum ConnectionSide {

	/** The side that initiated the connection. */
	CLIENT("CLIENT"),
	/** The side that accepted the connection. */
	SERVER("SERVER");
	
	/** Shared lookup array. Treat its contents as read-only. */
	public static final ConnectionSide[] VALUES = ConnectionSide.values();

	/** Text label accepted by {@link #of(String)}. */
	public final String value;

	ConnectionSide(String value) {
		this.value = value;
	}

	/**
	 * Looks up a connection side by its label, ignoring case.
	 * @param value label to look up
	 * @return the matching connection side
	 * @throws IllegalArgumentException if the label is null or unrecognized
	 */
	public static ConnectionSide of(String value) {
		
		for (ConnectionSide connectionSide : VALUES) {
			if (connectionSide.value.equalsIgnoreCase(value)) {
				return connectionSide;
			}
		}

		throw new IllegalArgumentException("Could not find an appropriate ConnectionSide for the value [" + value + "].");
	}

}
