package com.approok.provider.mssql;



/** SQL Server driver's integrated authentication scheme setting. */
public enum AuthenticationScheme {

	/** Ntlm. */
	NTLM("NTLM"), /** Java kerberos. */ JavaKerberos("JavaKerberos"),
	/** Native authentication. */
	NativeAuthentication("NativeAuthentication");

	/** Cached array of declared constants in declaration order. */
	public static final AuthenticationScheme[] VALUES = AuthenticationScheme.values();

	/** Value. */
	public final String value;

	AuthenticationScheme(String value) {
		this.value = value;
	}

	/**
	 * Looks up a SQL Server authentication scheme label without regard to case.
	 *
	 * @param value value reported to the JDBC driver
	 * @return matching authentication scheme
	 * @throws IllegalArgumentException the label does not identify a supported value
	 */
	public static AuthenticationScheme of(String value) {
		for (AuthenticationScheme sslMode : VALUES) {
			if (sslMode.value.equalsIgnoreCase(value)) {
				return sslMode;
			}
		}

		throw new IllegalArgumentException(
				"Could not find an appropriate Application Intent for the value [" + value + "].");
	}
}
