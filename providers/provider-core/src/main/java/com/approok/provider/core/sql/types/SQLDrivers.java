package com.approok.provider.core.sql.types;

/** Recognized JDBC driver display names. */
public enum SQLDrivers {

	/** My SQL. */
	MySQL("MySQL Connector/J");

	String[] values[];
	
	/** Cached array of declared constants in declaration order. */
	public static final SQLDrivers[] VALUES = SQLDrivers.values();

	/** Value. */
	public final String value;

	SQLDrivers(String value) {
		this.value = value;
	}

	/**
	 * Looks up a recognized driver display name without regard to case.
	 *
	 * @param value display name reported by the driver
	 * @return matching driver entry
	 * @throws IllegalArgumentException if the display name is unrecognized
	 */
	public static SQLDrivers of(String value) {
		for (SQLDrivers sqlDrivers  : VALUES) {
			if (sqlDrivers.value.equalsIgnoreCase(value)) {
				return sqlDrivers;
			}
		}

		throw new IllegalArgumentException("Could not find an appropriate SQLDrivers for the value [" + value + "].");
	}
	
}
