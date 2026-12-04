package com.approok.core.type;

/**
 * Selects HTTP Basic authentication or token-based authentication for a
 * {@link NodeType#RestAPIApp}.
 *
 * @author muharrem ugurelli
 */
public enum AuthType {

	/** Basic. */
	BASIC(1), /** Token. */ TOKEN(2);

	private final int value;

	AuthType(int value) {
		this.value = value;
	}

	/** {@return the numeric identifier assigned to the authentication mode} */
	public int getValue() {
		return value;
	}
}
