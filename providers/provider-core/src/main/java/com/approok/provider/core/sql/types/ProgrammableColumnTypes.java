package com.approok.provider.core.sql.types;


/**
 * kind of column/parameter:
 * <ul>
 * <li>procedureColumnUnknown - nobody knows</li>
 * <li>procedureColumnIn - IN parameter</li>
 * <li>procedureColumnInOut - INOUT parameter</li>
 * <li>procedureColumnOut - OUT parameter</li>
 * <li>procedureColumnReturn - procedure return value</li>
 * <li>procedureColumnResult - result column in ResultSet</li>
 * </ul>
 */
public class ProgrammableColumnTypes {

	/** Unknown. */
	public static final short UNKNOWN = 0;
	/** In. */
	public static final short IN = 1;
	/** Inout. */
	public static final short INOUT = 2;
	/** Out. */
	public static final short OUT = 3;
	/** Return. */
	public static final short RETURN = 4;
	/** Result. */
	public static final short RESULT = 5;

	/** Creates a programmable column types with default field values. */
	public ProgrammableColumnTypes() {

	}

}
