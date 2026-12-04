package com.approok.provider.mssql;



/** SQL Server driver's authentication mode setting. */
public enum Authentication {

	/** Active directory integrated. */
	ActiveDirectoryIntegrated("ActiveDirectoryIntegrated"), /** Active directory password. */ ActiveDirectoryPassword("ActiveDirectoryPassword"),
	/** Active directory msi. */
	ActiveDirectoryMSI("ActiveDirectoryMSI"), /** SQL password. */ SqlPassword("SqlPassword"), /** Not specified. */ NotSpecified("NotSpecified");

	/** Cached array of declared constants in declaration order. */
	public static final Authentication[] VALUES = Authentication.values();

	/** Value. */
	public final String value;

	Authentication(String value) {
		this.value = value;
	}

	/**
	 * Looks up a SQL Server authentication method label without regard to case.
	 *
	 * @param value value reported to the JDBC driver
	 * @return matching authentication method
	 * @throws IllegalArgumentException the label does not identify a supported value
	 */
	public static Authentication of(String value) {
		for (Authentication sslMode : VALUES) {
			if (sslMode.value.equalsIgnoreCase(value)) {
				return sslMode;
			}
		}

		throw new IllegalArgumentException(
				"Could not find an appropriate Application Intent for the value [" + value + "].");
	}
}
