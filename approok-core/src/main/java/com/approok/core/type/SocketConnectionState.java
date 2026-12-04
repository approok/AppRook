package com.approok.core.type;

/**
 * Connection state for a {@link com.approok.core.socket.NetworkSocket}.
 * 
 * @author muharrem ugurelli
 *
 */
public enum SocketConnectionState {

	/** Socket allocated before a connection is active. */
	CREATED(0), /** Socket with an established connection. */ CONNECTED(1), /** Socket whose connection has closed. */ DISCONNECTED(2), /** Socket attempting to establish a replacement connection. */ RECONNECTING(3), /** Socket with a re-established connection. */ RECONNECTED(4);

	private final int value;

	SocketConnectionState(int value) {
		this.value = value;
	}

	/** {@return the numeric identifier for the connection state} */
	public int getValue() {
		return value;
	}
}
