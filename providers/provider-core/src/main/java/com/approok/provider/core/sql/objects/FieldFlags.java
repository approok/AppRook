package com.approok.provider.core.sql.objects;



/**
 * Bit masks describing column attributes. Test a mask against a field's flags with bitwise AND.
 * Several attributes can be set simultaneously.
 */
public class FieldFlags {

	/** Creates a field flags with default field values. */
	public FieldFlags() {
	}
	
    /** Field flag not null. */
    public static final int FIELD_FLAG_NOT_NULL = 1;
    /** Field flag primary key. */
    public static final int FIELD_FLAG_PRIMARY_KEY = 2;
    /** Field flag unique key. */
    public static final int FIELD_FLAG_UNIQUE_KEY = 4;
    /** Field flag multiple key. */
    public static final int FIELD_FLAG_MULTIPLE_KEY = 8;
    /** Field flag blob. */
    public static final int FIELD_FLAG_BLOB = 16;
    /** Field flag unsigned. */
    public static final int FIELD_FLAG_UNSIGNED = 32;
    /** Field flag zerofill. */
    public static final int FIELD_FLAG_ZEROFILL = 64;
    /** Field flag binary. */
    public static final int FIELD_FLAG_BINARY = 128;
    /** Field flag auto increment. */
    public static final int FIELD_FLAG_AUTO_INCREMENT = 512;

}
