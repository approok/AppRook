package com.approok.provider.core.sql.types;


/**
 * Classification of objects returned by JDBC metadata APIs, including tables, routines and
 * their component descriptors.
 */
public enum DBObjectType {

	/** Schema. */
	SCHEMA("SCHEMA"),
	/** Table. */
	TABLE("TABLE" ),
	/** View. */
	VIEW("VIEW" ),
	/** System table. */
	SYSTEM_TABLE("SYSTEM_TABLE" ),
	/** Global temporary. */
	GLOBAL_TEMPORARY("GLOBAL_TEMPORARY" ),
	/** Local temporary. */
	LOCAL_TEMPORARY("LOCAL_TEMPORARY" ),
	/** Alias. */
	ALIAS("ALIAS" ),
	/** Synonym. */
	SYNONYM("SYNONYM" ),
	/** Column. */
	COLUMN("COLUMN" ),
	/** Privilege. */
	PRIVILEGE("PRIVILEGE"),
	/**
	 * this identifies table statistics that arereturned in conjunction with a
	 * table's index descriptions
	 */
	TABLE_INDEX_STATISTIC("TABLE_INDEX_STATISTIC" ),
	/**
	 * this is a clustered index
	 */
	TABLE_INDEX_CLUSTERED("TABLE_INDEX_CLUSTERED" ),
	/**
	 * this is a hashed index
	 */
	TABLE_INDEX_HASED("TABLE_INDEX_HASED" ),
	/**
	 * this is some other style of index
	 */
	TABLE_INDEX_OTHER("TABLE_INDEX_OTHER" ),

	/**
	 * Cannot determine if a return valueor table will be returned
	 */
	FUNCTION_RESULT_UNKNOWN("FUNCTION_RESULT_UNKNOWN" ),

	/**
	 * Does not return a table
	 */
	FUNCTION_NO_TABLE("FUNCTION_NO_TABLE" ),

	/**
	 * Returns a table
	 */
	FUNCTION_RETURNS_TABLE("FUNCTION_RETURNS_TABLE" ),

	/**
	 * Cannot determine if a return value will be returned
	 */
	PROCEDURE_RESULT_UNKNOWN("PROCEDURE_RESULT_UNKNOWN" ),

	/**
	 * Does not return a return value
	 */
	PROCEDURE_NO_RESULT("PROCEDURE_RESULT_UNKNOWN" ),

	/**
	 * Returns a return value
	 */
	PROCEDURE_RETURNS_RESULT("PROCEDURE_RETURN_RESULT" );

	/** Cached array of declared constants in declaration order. */
	public static final DBObjectType[] VALUES = DBObjectType.values();

	/** Value. */
	public final String value;

	DBObjectType(String value) {
		this.value = value;
	}

	/**
	 * Creates a db object type from the supplied input.
	 *
	 * @param value value to use
	 * @return the resulting db object type
	 */
	public static DBObjectType of(String value) {
		for (DBObjectType dbObjectType : VALUES) {
			if (dbObjectType.value.equalsIgnoreCase(value)) {
				return dbObjectType;
			}
		}

		throw new IllegalArgumentException("Could not find an appropriate DBObjectType for the value [" + value + "].");
	}
}
