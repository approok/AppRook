package com.approok.provider.mssql;

/** Connection intent used by the SQL Server driver when selecting a server role. */
public enum ApplicationIntent {
	
	/** Read only. */
	ReadOnly("ReadOnly"), /** Read write. */ ReadWrite("ReadWrite");

	/** Cached array of declared constants in declaration order. */
	public static final ApplicationIntent[] VALUES = ApplicationIntent.values();

	/** Value. */
	public final String value;

	ApplicationIntent(String value) {
		this.value = value;
	} 

	/**
	 * Looks up a SQL Server application intent label without regard to case.
	 *
	 * @param value value reported to the JDBC driver
	 * @return matching application intent
	 * @throws IllegalArgumentException the label does not identify a supported value
	 */
	public static ApplicationIntent of(String value) {
		for (ApplicationIntent sslMode : VALUES) {
			if (sslMode.value.equalsIgnoreCase(value)) {
				return sslMode;
			}
		}

		throw new IllegalArgumentException(
				"Could not find an appropriate Application Intent for the value [" + value + "].");
	}
}
