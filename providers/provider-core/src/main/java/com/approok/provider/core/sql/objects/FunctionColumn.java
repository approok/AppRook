package com.approok.provider.core.sql.objects;



import java.sql.Types;

import com.approok.core.json.JsonObject;
import com.approok.provider.core.sql.types.DBObjectType;


/**
 * JDBC metadata for one function argument, return value or result column. Use the column type
 * code to distinguish its role and the JDBC data type to interpret its value.
 */
public class FunctionColumn implements DBObject {

	/** Creates a function column with default field values. */
	public FunctionColumn() {
	}

	/**
	 * procedure catalog (may be null)
	 */
	private String functionCatalog;
	/**
	 * procedure schema (may be null)
	 */
	private String functionSchema;
	/**
	 * procedure name
	 */
	private String functionName;

	/**
	 * column/parameter name
	 */
	private String columnName;

	/**
	 * kind of column/parameter:
	 * <ul>
	 * <li>functionColumnUnknown - nobody knows</li>
	 * <li>functionColumnIn - IN parameter</li>
	 * <li>functionColumnInOut - INOUT parameter</li>
	 * <li>functionColumnOut - OUT parameter</li>
	 * <li>functionColumnReturn - function return value</li>
	 * <li>functionColumnResult - Indicates that the parameter or column is a column in the ResultSet</li>
	 * </ul>
	 */
	private short columnType;

	/**
	 * SQL type from {@link Types}
	 */
	private int dataType;

	/**
	 * SQL type name, for a UDT type thetype name is fully qualified
	 */
	private String typeName;

	/**
	 * precision
	 */
	private int precision;

	/**
	 * length in bytes of data
	 */
	private int lenght;

	/**
	 * scale - null is returned for data types where SCALE is not applicable.
	 */
	private short scale;

	/**
	 * radix
	 */
	private short radix;

	/**
	 * can it contain NULL.
	 * <ul>
	 * <li>procedureNoNulls - does not allow NULL values</li>
	 * <li>procedureNullable - allows NULL values</li>
	 * <li>procedureNullableUnknown - nullability unknown</li>
	 * </ul>
	 */
	private short nullable;

	/**
	 * comment describing parameter/column
	 */
	private String remarks;

	/**
	 * String default value for the column, which should be interpreted as a string
	 * when the value is enclosed in single quotes (may be null)
	 * <ul>
	 * <li>The string NULL (not enclosed in quotes) - if NULL was specified as the
	 * default value
	 * <li>
	 * <li>TRUNCATE (not enclosed in quotes) - if the specified default value cannot
	 * be represented without truncation
	 * <li>
	 * <li>NULL - if a default value was not specified
	 * <li>
	 * </ul>
	 */
	private String columnDef;

	/**
	 * reserved for future use
	 */
	private int sqldataType;

	/**
	 * reserved for future use
	 */
	private int sqlDatetimeSub;

	/**
	 * the maximum length of binary and character based columns. For any other data
	 * type the returned value is a NULL
	 */
	private double charOctetLenght;

	/**
	 * the ordinal position, starting from 1, for the input and output parameters
	 * for a procedure. A value of 0 is returned if this row describes the
	 * procedure's return value. For result set columns, it is the ordinal position
	 * of the column in the result set starting from 1. If there are multiple result
	 * sets, the column ordinal positions are implementation defined.
	 */
	private int ordinalPosition;

	/**
	 * ISO rules are used to determine the nullability for a column.
	 * <ul>
	 * <li>YES --- if the column can include NULLs</li>
	 * <li>NO --- if the column cannot include NULLs</li>
	 * <li>empty string --- if the nullability for thecolumn is unknown</li>
	 * </ul>
	 */
	private String isNullable;

	/**
	 * the name which uniquely identifies this procedure within its schema.
	 */
	private String specificName;

	/**
	 * Converts the jsonObject defined as below to the FunctionColumn
	 * <OL>
	 * <LI><B>FUNCTION_CAT</B> String {@code =>} function catalog (may be
	 * <code>null</code>)
	 * <LI><B>FUNCTION_SCHEM</B> String {@code =>} function schema (may be
	 * <code>null</code>)
	 * <LI><B>FUNCTION_NAME</B> String {@code =>} function name. This is the name
	 * used to invoke the function
	 * <LI><B>COLUMN_NAME</B> String {@code =>} column/parameter name
	 * <LI><B>COLUMN_TYPE</B> Short {@code =>} kind of column/parameter:
	 * <UL>
	 * <LI>functionColumnUnknown - nobody knows
	 * <LI>functionColumnIn - IN parameter
	 * <LI>functionColumnInOut - INOUT parameter
	 * <LI>functionColumnOut - OUT parameter
	 * <LI>functionColumnReturn - function return value
	 * <LI>functionColumnResult - Indicates that the parameter or column is a column
	 * in the <code>ResultSet</code>
	 * </UL>
	 * <LI><B>DATA_TYPE</B> int {@code =>} SQL type from java.sql.Types
	 * <LI><B>TYPE_NAME</B> String {@code =>} SQL type name, for a UDT type the type
	 * name is fully qualified
	 * <LI><B>PRECISION</B> int {@code =>} precision
	 * <LI><B>LENGTH</B> int {@code =>} length in bytes of data
	 * <LI><B>SCALE</B> short {@code =>} scale - null is returned for data types
	 * where SCALE is not applicable.
	 * <LI><B>RADIX</B> short {@code =>} radix
	 * <LI><B>NULLABLE</B> short {@code =>} can it contain NULL.
	 * <UL>
	 * <LI>functionNoNulls - does not allow NULL values
	 * <LI>functionNullable - allows NULL values
	 * <LI>functionNullableUnknown - nullability unknown
	 * </UL>
	 * <LI><B>REMARKS</B> String {@code =>} comment describing column/parameter
	 * <LI><B>CHAR_OCTET_LENGTH</B> int {@code =>} the maximum length of binary and
	 * character based parameters or columns. For any other datatype the returned
	 * value is a NULL
	 * <LI><B>ORDINAL_POSITION</B> int {@code =>} the ordinal position, starting
	 * from 1, for the input and output parameters. A value of 0 is returned if this
	 * row describes the function's return value. For result set columns, it is the
	 * ordinal position of the column in the result set starting from 1.
	 * <LI><B>IS_NULLABLE</B> String {@code =>} ISO rules are used to determine the
	 * nullability for a parameter or column.
	 * <UL>
	 * <LI>YES --- if the parameter or column can include NULLs
	 * <LI>NO --- if the parameter or column cannot include NULLs
	 * <LI>empty string --- if the nullability for the parameter or column is
	 * unknown
	 * </UL>
	 * <LI><B>SPECIFIC_NAME</B> String {@code =>} the name which uniquely identifies
	 * this function within its schema. This is a user specified, or DBMS generated,
	 * name that may be different then the <code>FUNCTION_NAME</code> for example
	 * with overload functions
	 * </OL>
	 *
	 * @param jsonObject JSON object containing the input fields
	 * @return the resulting function column
	 */
	public static FunctionColumn fromRawJson(JsonObject jsonObject) {
		try {
			FunctionColumn column = new FunctionColumn();
			column.setFunctionCatalog(jsonObject.getString("FUNCTION_CAT")== null ? "" : jsonObject.getString("FUNCTION_CAT"));
			column.setFunctionSchema(jsonObject.getString("FUNCTION_SCHEM")== null ? "" : jsonObject.getString("FUNCTION_SCHEM"));
			column.setFunctionName(jsonObject.getString("FUNCTION_NAME")== null ? "" : jsonObject.getString("FUNCTION_NAME"));
			column.setColumnName(jsonObject.getString("COLUMN_NAME")== null ? "" : jsonObject.getString("COLUMN_NAME"));
			column.setColumnType(jsonObject.getString("COLUMN_TYPE")== null ? -1 : Short.parseShort(jsonObject.getString("COLUMN_TYPE")));
			column.setDataType(jsonObject.getString("DATA_TYPE")== null ? -1 : jsonObject.getInteger("DATA_TYPE"));
			column.setTypeName(jsonObject.getString("TYPE_NAME")== null ? "" : jsonObject.getString("TYPE_NAME"));
			column.setPrecision(jsonObject.getString("PRECISION")== null ? -1 : jsonObject.getInteger("PRECISION"));
			column.setLenght(jsonObject.getString("LENGTH")== null ? -1 : jsonObject.getInteger("LENGTH"));
			column.setScale(jsonObject.getString("SCALE")== null ? -1 : Short.parseShort(jsonObject.getString("SCALE")));
			column.setRadix(jsonObject.getString("RADIX")== null ? -1 : Short.parseShort(jsonObject.getString("RADIX")));
			column.setNullable(jsonObject.getString("NULLABLE")== null ? -1 : Short.parseShort(jsonObject.getString("NULLABLE")));
			column.setRemarks(jsonObject.getString("REMARKS")== null ? "" : jsonObject.getString("REMARKS"));
			column.setCharOctetLenght(jsonObject.getString("CHAR_OCTET_LENGTH")== null ? -1 : jsonObject.getDouble("CHAR_OCTET_LENGTH"));
			column.setOrdinalPosition(jsonObject.getString("ORDINAL_POSITION")== null ? -1 : jsonObject.getInteger("ORDINAL_POSITION"));
			column.setIsNullable(jsonObject.getString("IS_NULLABLE")== null ? "" : jsonObject.getString("IS_NULLABLE"));
			column.setSpecificName(jsonObject.getString("SPECIFIC_NAME")== null ? "" : jsonObject.getString("SPECIFIC_NAME"));
			return column;
		} catch (Exception e) {
			throw e;
		}

	}


	/** {@inheritDoc} */
	public DBObjectType getType() {
		return DBObjectType.COLUMN;
	}

	/**
	 * Returns the column name.
	 *
	 * @return the columnName
	 */
	public String getColumnName() {
		return columnName;
	}

	/**
	 * Sets the column name.
	 *
	 * @param columnName the columnName to set
	 */
	public void setColumnName(String columnName) {
		this.columnName = columnName;
	}

	/**
	 * Returns the column type.
	 *
	 * @return the columnType
	 */
	public short getColumnType() {
		return columnType;
	}

	/**
	 * Sets the column type.
	 *
	 * @param columnType the columnType to set
	 */
	public void setColumnType(short columnType) {
		this.columnType = columnType;
	}

	/**
	 * Returns the type name.
	 *
	 * @return the typeName
	 */
	public String getTypeName() {
		return typeName;
	}

	/**
	 * Sets the type name.
	 *
	 * @param typeName the typeName to set
	 */
	public void setTypeName(String typeName) {
		this.typeName = typeName;
	}

	/**
	 * Returns the precision.
	 *
	 * @return the precision
	 */
	public int getPrecision() {
		return precision;
	}

	/**
	 * Sets the precision.
	 *
	 * @param precision the precision to set
	 */
	public void setPrecision(int precision) {
		this.precision = precision;
	}

	/**
	 * Returns the scale.
	 *
	 * @return the scale
	 */
	public short getScale() {
		return scale;
	}

	/**
	 * Sets the scale.
	 *
	 * @param scale the scale to set
	 */
	public void setScale(short scale) {
		this.scale = scale;
	}

	/**
	 * Returns the length.
	 *
	 * @return the lenght
	 */
	public int getLenght() {
		return lenght;
	}

	/**
	 * Sets the length.
	 *
	 * @param lenght the lenght to set
	 */
	public void setLenght(int lenght) {
		this.lenght = lenght;
	}

	/**
	 * Returns the radix.
	 *
	 * @return the radix
	 */
	public short getRadix() {
		return radix;
	}

	/**
	 * Sets the radix.
	 *
	 * @param radix the radix to set
	 */
	public void setRadix(short radix) {
		this.radix = radix;
	}

	/**
	 * Returns the driver-reported nullability code.
	 *
	 * @return the nullable
	 */
	public short getNullable() {
		return nullable;
	}

	/**
	 * Sets the driver-reported nullability code.
	 *
	 * @param nullable the nullable to set
	 */
	public void setNullable(short nullable) {
		this.nullable = nullable;
	}

	/**
	 * Returns the remarks.
	 *
	 * @return the remarks
	 */
	public String getRemarks() {
		return remarks;
	}

	/**
	 * Sets the remarks.
	 *
	 * @param remarks the remarks to set
	 */
	public void setRemarks(String remarks) {
		this.remarks = remarks;
	}

	/**
	 * Returns the default value expression reported by the database.
	 *
	 * @return the columnDef
	 */
	public String getColumnDef() {
		return columnDef;
	}

	/**
	 * Sets the default value expression reported by the database.
	 *
	 * @param columnDef the columnDef to set
	 */
	public void setColumnDef(String columnDef) {
		this.columnDef = columnDef;
	}

	/**
	 * Returns the sqldata type.
	 *
	 * @return the sqldataType
	 */
	public int getSqldataType() {
		return sqldataType;
	}

	/**
	 * Sets the sqldata type.
	 *
	 * @param sqldataType the sqldataType to set
	 */
	public void setSqldataType(int sqldataType) {
		this.sqldataType = sqldataType;
	}

	/**
	 * Returns the SQL datetime sub.
	 *
	 * @return the sqlDatetimeSub
	 */
	public int getSqlDatetimeSub() {
		return sqlDatetimeSub;
	}

	/**
	 * Sets the SQL datetime sub.
	 *
	 * @param sqlDatetimeSub the sqlDatetimeSub to set
	 */
	public void setSqlDatetimeSub(int sqlDatetimeSub) {
		this.sqlDatetimeSub = sqlDatetimeSub;
	}

	/**
	 * Returns the maximum character data length in bytes.
	 *
	 * @return the charOctetLenght
	 */
	public double getCharOctetLenght() {
		return charOctetLenght;
	}

	/**
	 * Sets the maximum character data length in bytes.
	 *
	 * @param charOctetLenght the charOctetLenght to set
	 */
	public void setCharOctetLenght(double charOctetLenght) {
		this.charOctetLenght = charOctetLenght;
	}

	/**
	 * Returns the one-based position reported by the driver.
	 *
	 * @return the ordinalPosition
	 */
	public int getOrdinalPosition() {
		return ordinalPosition;
	}

	/**
	 * Sets the one-based position reported by the driver.
	 *
	 * @param ordinalPosition the ordinalPosition to set
	 */
	public void setOrdinalPosition(int ordinalPosition) {
		this.ordinalPosition = ordinalPosition;
	}

	/**
	 * Returns the driver-reported nullability text.
	 *
	 * @return the isNullable
	 */
	public String getIsNullable() {
		return isNullable;
	}

	/**
	 * Sets the driver-reported nullability text.
	 *
	 * @param isNullable the isNullable to set
	 */
	public void setIsNullable(String isNullable) {
		this.isNullable = isNullable;
	}

	/**
	 * Returns the specific name.
	 *
	 * @return the specificName
	 */
	public String getSpecificName() {
		return specificName;
	}

	/**
	 * Sets the specific name.
	 *
	 * @param specificName the specificName to set
	 */
	public void setSpecificName(String specificName) {
		this.specificName = specificName;
	}

	/**
	 * Returns the JDBC type code.
	 *
	 * @return the dataType
	 */
	public int getDataType() {
		return dataType;
	}

	/**
	 * Sets the JDBC type code.
	 *
	 * @param dataType the dataType to set
	 */
	public void setDataType(int dataType) {
		this.dataType = dataType;
	}

	/**
	 * Returns the function catalog.
	 *
	 * @return the functionCatalog
	 */
	public String getFunctionCatalog() {
		return functionCatalog;
	}

	/**
	 * Sets the function catalog.
	 *
	 * @param functionCatalog the functionCatalog to set
	 */
	public void setFunctionCatalog(String functionCatalog) {
		this.functionCatalog = functionCatalog;
	}

	/**
	 * Returns the function schema.
	 *
	 * @return the functionSchema
	 */
	public String getFunctionSchema() {
		return functionSchema;
	}

	/**
	 * Sets the function schema.
	 *
	 * @param functionSchema the functionSchema to set
	 */
	public void setFunctionSchema(String functionSchema) {
		this.functionSchema = functionSchema;
	}

	/**
	 * Returns the function name.
	 *
	 * @return the functionName
	 */
	public String getFunctionName() {
		return functionName;
	}

	/**
	 * Sets the function name.
	 *
	 * @param functionName the functionName to set
	 */
	public void setFunctionName(String functionName) {
		this.functionName = functionName;
	}

}
