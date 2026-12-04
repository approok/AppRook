package com.approok.core.type;

/** Identifies the representation used by an encoded message body. */
public enum MessageBodyType {
	/** Byte array. */
	BYTE_ARRAY(1), /** String. */ STRING(2), /** JSON object. */ JSONOBJECT(3), /** JSON array. */ JSONARRAY(4), /** Buffer. */ BUFFER(5), /** Object. */ OBJECT(6);

	private final int value;

	MessageBodyType(int value) {
		this.value = value;
	}

	/** {@return the numeric identifier assigned to this constant} */
	public int getValue() {
		return value;
	}

	/**
	 * Looks up a constant by its zero-based position in declaration order.
	 * @param val zero-based ordinal
	 * @return the body type at the given ordinal, or null if out of range
	 */
	public static MessageBodyType valueOf(int val) {
		for (int i = 0; i < MessageBodyType.values().length; i++) {
			if (val == i) {
				return MessageBodyType.values()[i];
			}

		}
		return null;
	}
}
