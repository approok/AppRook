package com.approok.core.type;


/** Identifies the criterion that an access-control entry matches. */
public enum AccessEntryType {

	/** Host. */
	HOST(1), /** Method. */ METHOD(2), /** Node name. */ NODE_NAME(3),	/** Subnet. */ SUBNET(4),/** Any. */ ANY(5) ;

	private final int value;

	AccessEntryType(int value) {
		this.value = value;
	}

	/** {@return the numeric identifier for this match criterion} */
	public int getValue() {
		return value;
	}
	

}
