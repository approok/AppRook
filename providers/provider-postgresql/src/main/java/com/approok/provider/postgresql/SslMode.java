package com.approok.provider.postgresql;

/** PostgreSQL driver TLS policy for connections made with these options. */
public enum SslMode {

	/**
	 * I don't care about security and don't want to pay the overhead for encryption
	 */
	DISABLE("disable"),

	/**
	 * I don't care about security but will pay the overhead for encryption if the server insists on it
	 */
	ALLOW("allow"),

	/**
	 * I don't care about encryption but will pay the overhead of encryption if the server supports it
	 */
	PREFER("prefer"),

	/**
	 * I want my data to be encrypted, and I accept the overhead. I trust that the network will make sure I always connect to the server I want.
	 */
	REQUIRE("require"),

	/**
	 * I want my data encrypted, and I accept the overhead. I want to be sure that I connect to a server that I trust.
	 **/
	VERIFY_CA("verify-ca"),

	/**
	 * I want my data encrypted, and I accept the overhead. I want to be sure that I connect to a server I trust, and that it's the one I specify.
	 */
	VERIFY_FULL("verify-full");

	/** Cached array of declared constants in declaration order. */
	public static final SslMode[] VALUES = SslMode.values();

	/** Value. */
	public final String value;

	SslMode(String value) {
		this.value = value;
	}

	/**
	 * Looks up the driver's TLS mode label without regard to case.
	 *
	 * @param value mode text used in the driver configuration
	 * @return matching TLS mode
	 * @throws IllegalArgumentException the text does not identify a supported mode
	 */
	public static SslMode of(String value) {
		for (SslMode sslMode : VALUES) {
			if (sslMode.value.equalsIgnoreCase(value)) {
				return sslMode;
			}
		}

		throw new IllegalArgumentException("Could not find an appropriate SSL mode for the value [" + value + "].");
	}
}
