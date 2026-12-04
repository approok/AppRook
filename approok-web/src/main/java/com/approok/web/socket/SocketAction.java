package com.approok.web.socket;

/** Action identifiers parsed from the WebSocket bridge's message envelope. */
public enum SocketAction {

	/** Register event. */
	REGISTER_EVENT("REGISTER_EVENT"),/** Request. */ REQUEST("REQUEST");

	/** Cached array of declared constants in declaration order. */
	public static final SocketAction[] VALUES = SocketAction.values();

	/** Value. */
	public final String value;

	SocketAction(String value) {
		this.value = value;
	}

	/**
	 * Looks up an exact WebSocket action identifier.
	 *
	 * @param value protocol action text
	 * @return matching action
	 * @throws IllegalArgumentException if the action is unrecognized
	 */
	public static SocketAction of(String value) {

		for (SocketAction socketActions : VALUES) {
			if (socketActions.value.equals(value)) {
				return socketActions;
			}
		}

		throw new IllegalArgumentException("Could not find an appropriate SocketAction for the value [" + value + "].");
	}

}
