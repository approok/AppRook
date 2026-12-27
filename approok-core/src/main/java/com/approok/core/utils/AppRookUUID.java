package com.approok.core.utils;

import java.util.UUID;

/**
 * Generates identifiers and renders bytes in hexadecimal using {@link WiUUID}.
 *
 * @since 1.0.0
 */
public class AppRookUUID {

	/** Creates an identifier helper. */
	public AppRookUUID() {
	}

	/** {@return an identifier with time-derived high bits and a random low portion} */
	public static UUID timeBasedUUID() {
		return WiUUID.timeBasedUUID();
	}

	/** {@return a standard random UUID} */
	public static UUID randomUUID() {
		return WiUUID.randomUUID();
	}

	/** {@return the lowercase hexadecimal SHA-256 digest of a random UUID, or null if generation fails} */
	public static String getUniqKey() {
		return WiUUID.getUniqKey();
	}

	/**
	 * Renders each byte as two lowercase hexadecimal digits.
	 * @param bytes bytes to render
	 * @return concatenated hexadecimal digits
	 * @throws NullPointerException if {@code bytes} is null
	 */
	public static String toHex(byte[] bytes) {
		return WiUUID.toHex(bytes);
	}
}
