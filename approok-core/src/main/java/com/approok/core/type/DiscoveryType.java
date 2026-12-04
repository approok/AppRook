package com.approok.core.type;

/**
 * Selects TCP or HTTP discovery for cluster membership.
 *
 * @author muharrem ugurelli
 */
public enum DiscoveryType {

	/** TCP. */
	TCP(1), /** HTTP. */ HTTP(2);

	private final int value;

	DiscoveryType(int value) {
		this.value = value;
	}

	/** {@return the numeric identifier for the discovery transport} */
	public int getValue() {
		return value;
	}
}
