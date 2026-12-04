package com.approok.provider.core.sql.objects;

import java.sql.JDBCType;
import java.sql.ResultSetMetaData;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;

import com.approok.core.json.JsonObject;
import com.approok.provider.core.sql.types.DBObjectType;

/**
 * Mutable description of a database column. Use {@link #fromMetaData(ResultSetMetaData, int)}
 * for result-set column labels and JDBC types, or {@link #fromRawJson(JsonObject)} for a row from
 * JDBC column introspection. Fields depend on the metadata source and driver.
 */
public class Column implements DBObject {

	/** Creates a column with default field values. */
	public Column() {
	}

	// microsoft.sql.Types.DATETIMEOFFSET is a driver-specific type code.
	private static final int SQLSERVER_DATETIMEOFFSET = -155;

	private String tableCatalog;
	private String tableSchema;
	private String tableName;
	private String columnName;

	/**
	 * {@code =>} SQL type from {@link Types}
	 */
	private int dataType;

	private JDBCType jdbcType;
	/**
	 * String {@code =>} Data source dependent type name,
	 */
	private String typeName;

	private int columnSize;

	/**
	 * the number of fractional digits. Null is returned for data types where
	 * DECIMAL_DIGITS is not applicable.
	 */
	private int decimalDigits;

	/**
	 * Radix (typically either 10 or 2)
	 */
	private int numPrecRadix;

	/**
	 * int {@code =>} is NULL allowed.
	 * <UL>
	 * <LI>columnNoNulls - might not allow <code>NULL</code> values
	 * <LI>columnNullable - definitely allows <code>NULL</code> values
	 * <LI>columnNullableUnknown - nullability unknown
	 * </UL>
	 */
	private int nullable;

	/**
	 * String {@code =>} comment describing column (may be <code>null</code>)
	 */
	private String remarks;

	/**
	 * <B>COLUMN_DEF</B> String {@code =>} default value for the column, which
	 * should be interpreted as a string when the value is enclosed in
	 */
	private String columnDef;

	private int sqlDataType;

	private int sqlDateTimeSub;

	/**
	 * for char types the maximum number of bytes in the column
	 */
	private int charOctetLenght;

	/**
	 * index of column in table (starting at 1)
	 */
	private int ordinalPosition;

	/**
	 * ISO rules are used to determine the nullability for a column.
	 */
	private String isoNullable;

	/**
	 * catalog of table that is the scope of a reference attribute
	 * (<code>null</code> if DATA_TYPE isn't REF)
	 */
	private String scopeCatalog;

	/**
	 * String {@code =>} schema of table that is the scope of a reference attribute
	 * (<code>null</code> if the DATA_TYPE isn't REF)
	 */
	private String scopeSchema;

	/**
	 * {@code =>} table name that this the scope of a reference attribute
	 * (<code>null</code> if the DATA_TYPE isn't REF)
	 */
	private String scopeTable;

	/**
	 * source type of a distinct type or user-generated Ref type, SQL type from
	 * java.sql.Types (<code>null</code> if DATA_TYPE isn't DISTINCT or
	 * user-generated REF)
	 */
	private short sourceDataType;

	/**
	 * Indicates whether this column is auto incremented
	 * <UL>
	 * <LI>YES --- if the column is auto incremented
	 * <LI>NO --- if the column is not auto incremented
	 * <LI>empty string --- if it cannot be determined whether the column is auto
	 * incremented
	 * </UL>
	 */
	private String autoincrement;

	/**
	 * Indicates whether this is a generated column
	 * <UL>
	 * <LI>YES --- if this a generated column
	 * <LI>NO --- if this not a generated column
	 * <LI>empty string --- if it cannot be determined whether this is a generated
	 * column
	 * </UL>
	 */
	private String generatedColumn;

	/**
	 * Column label is SQL alias for the column
	 */
	private String columnLabel;

	private String className;

	private List<Privilege> privileges = new ArrayList<Privilege>();

	/**
	 * Maps a metadata row with JDBC {@code getColumns} labels to a column description. Supply all
	 * fields read by the mapper. Blank values use field-specific defaults.
	 *
	 * @param jsonObject JDBC metadata row represented as a JSON object
	 * @return populated column description
	 */

	public static Column fromRawJson(JsonObject jsonObject) {
		try {
			Column column = new Column();
			column.setTableCatalog(
					jsonObject.getString("TABLE_CAT").isBlank() ? "" : jsonObject.getString("TABLE_CAT"));
			column.setTableSchema(
					jsonObject.getString("TABLE_SCHEM").isBlank() ? "" : jsonObject.getString("TABLE_SCHEM"));
			column.setTableName(jsonObject.getString("TABLE_NAME").isBlank() ? "" : jsonObject.getString("TABLE_NAME"));
			column.setColumnName(
					jsonObject.getString("COLUMN_NAME").isBlank() ? "" : jsonObject.getString("COLUMN_NAME"));
			column.setDataType(jsonObject.getString("DATA_TYPE").isBlank() ? -1 : jsonObject.getInteger("DATA_TYPE"));
			column.setTypeName(jsonObject.getString("TYPE_NAME").isBlank() ? "" : jsonObject.getString("TYPE_NAME"));
			column.setColumnSize(
					jsonObject.getString("COLUMN_SIZE").isBlank() ? 0 : jsonObject.getInteger("COLUMN_SIZE"));
			column.setDecimalDigits(
					jsonObject.getString("DECIMAL_DIGITS").isBlank() ? 0 : jsonObject.getInteger("DECIMAL_DIGITS"));
			column.setNumPrecRadix(
					jsonObject.getString("NUM_PREC_RADIX").isBlank() ? 0 : jsonObject.getInteger("NUM_PREC_RADIX"));
			column.setNullable(jsonObject.getString("NULLABLE").isBlank() ? -1 : jsonObject.getInteger("NULLABLE"));
			column.setRemarks(jsonObject.getString("REMARKS").isBlank() ? "" : jsonObject.getString("REMARKS"));
			column.setColumnDef(jsonObject.getString("COLUMN_DEF").isBlank() ? "" : jsonObject.getString("COLUMN_DEF"));
			column.setSqlDataType(
					jsonObject.getString("SQL_DATA_TYPE").isBlank() ? -1 : jsonObject.getInteger("SQL_DATA_TYPE"));
			column.setSqlDateTimeSub(jsonObject.getString("SQL_DATETIME_SUB").isBlank() ? -1
					: jsonObject.getInteger("SQL_DATETIME_SUB"));
			column.setCharOctetLenght(jsonObject.getString("CHAR_OCTET_LENGTH").isBlank() ? -1
					: jsonObject.getInteger("CHAR_OCTET_LENGTH"));
			column.setOrdinalPosition(jsonObject.getString("ORDINAL_POSITION").isBlank() ? -1
					: jsonObject.getInteger("ORDINAL_POSITION"));
			column.setIsoNullable(
					jsonObject.getString("IS_NULLABLE").isBlank() ? "" : jsonObject.getString("IS_NULLABLE"));
			column.setScopeCatalog(
					jsonObject.getString("SCOPE_CATALOG").isBlank() ? "" : jsonObject.getString("SCOPE_CATALOG"));
			column.setScopeSchema(
					jsonObject.getString("SCOPE_SCHEMA").isBlank() ? "" : jsonObject.getString("SCOPE_SCHEMA"));
			column.setScopeTable(
					jsonObject.getString("SCOPE_CATALOG").isBlank() ? "" : jsonObject.getString("SCOPE_CATALOG"));
			column.setScopeCatalog(
					jsonObject.getString("SCOPE_TABLE").isBlank() ? "" : jsonObject.getString("SCOPE_TABLE"));
			column.setSourceDataType(jsonObject.getString("SOURCE_DATA_TYPE").isBlank() ? 0
					: Short.valueOf(jsonObject.getInteger("SOURCE_DATA_TYPE").toString()));
			column.setAutoincrement(
					jsonObject.getString("IS_AUTOINCREMENT").isBlank() ? "" : jsonObject.getString("IS_AUTOINCREMENT"));
			column.setGeneratedColumn(jsonObject.getString("IS_GENERATEDCOLUMN").isBlank() ? ""
					: jsonObject.getString("IS_GENERATEDCOLUMN"));
			column.setJdbcType(column.resolveJdbcType());

			return column;
		} catch (Exception e) {
			throw e;
		}

	}

	/**
	 * Reads one column of a result set's metadata without moving or closing the result set.
	 *
	 * @param metaData metadata supplied by the JDBC result set
	 * @param fieldIndex one-based JDBC column index
	 * @return populated column, or {@code null} if the driver or mapping reports an exception
	 */
	public static Column fromMetaData(ResultSetMetaData metaData, int fieldIndex) {
		try {

			Column column = new Column();

			column.tableCatalog = metaData.getCatalogName(fieldIndex);
			column.tableSchema = metaData.getSchemaName(fieldIndex);

			column.tableName = metaData.getTableName(fieldIndex);
			column.columnName = metaData.getColumnName(fieldIndex);
			column.columnLabel = metaData.getColumnLabel(fieldIndex);
			column.columnSize = metaData.getColumnDisplaySize(fieldIndex);
			column.dataType = metaData.getColumnType(fieldIndex);
			column.decimalDigits = metaData.getPrecision(fieldIndex);
			column.numPrecRadix = metaData.getScale(fieldIndex);
			column.typeName = metaData.getColumnTypeName(fieldIndex);
			column.className = metaData.getColumnClassName(fieldIndex);
			column.jdbcType = column.resolveJdbcType();
			return column;
		} catch (Exception e) {
			e.printStackTrace();
			return null;
		}
	}

	private JDBCType resolveJdbcType() {
		if (dataType == SQLSERVER_DATETIMEOFFSET && "datetimeoffset".equalsIgnoreCase(typeName)) {
			return JDBCType.TIMESTAMP_WITH_TIMEZONE;
		}
		return JDBCType.valueOf(dataType);
	}

	/** {@inheritDoc} */
	public DBObjectType getType() {
		return DBObjectType.COLUMN;
	}

	/**
	 * Returns the table catalog.
	 *
	 * @return the tableCatalog
	 */
	public String getTableCatalog() {
		return tableCatalog;
	}

	/**
	 * Sets the table catalog.
	 *
	 * @param tableCatalog the tableCatalog to set
	 */
	public void setTableCatalog(String tableCatalog) {
		this.tableCatalog = tableCatalog;
	}

	/**
	 * Returns the table schema.
	 *
	 * @return the tableSchema
	 */
	public String getTableSchema() {
		return tableSchema;
	}

	/**
	 * Sets the table schema.
	 *
	 * @param tableSchema the tableSchema to set
	 */
	public void setTableSchema(String tableSchema) {
		this.tableSchema = tableSchema;
	}

	/**
	 * Returns the table name.
	 *
	 * @return the tableName
	 */
	public String getTableName() {
		return tableName;
	}

	/**
	 * Sets the table name.
	 *
	 * @param tableName the tableName to set
	 */
	public void setTableName(String tableName) {
		this.tableName = tableName;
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
	 * Returns the number of decimal digits.
	 *
	 * @return the decimalDigits
	 */
	public int getDecimalDigits() {
		return decimalDigits;
	}

	/**
	 * Sets the number of decimal digits.
	 *
	 * @param decimalDigits the decimalDigits to set
	 */
	public void setDecimalDigits(int decimalDigits) {
		this.decimalDigits = decimalDigits;
	}

	/**
	 * Returns the radix for numeric precision.
	 *
	 * @return the numPrecRadix
	 */
	public int getNumPrecRadix() {
		return numPrecRadix;
	}

	/**
	 * Sets the radix for numeric precision.
	 *
	 * @param numPrecRadix the numPrecRadix to set
	 */
	public void setNumPrecRadix(int numPrecRadix) {
		this.numPrecRadix = numPrecRadix;
	}

	/**
	 * Returns the driver-reported nullability code.
	 *
	 * @return the nullable
	 */
	public int getNullable() {
		return nullable;
	}

	/**
	 * Sets the driver-reported nullability code.
	 *
	 * @param nullable the nullable to set
	 */
	public void setNullable(int nullable) {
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
	 * Returns the driver-reported SQL data type code.
	 *
	 * @return the sqlDataType
	 */
	public int getSqlDataType() {
		return sqlDataType;
	}

	/**
	 * Sets the driver-reported SQL data type code.
	 *
	 * @param sqlDataType the sqlDataType to set
	 */
	public void setSqlDataType(int sqlDataType) {
		this.sqlDataType = sqlDataType;
	}

	/**
	 * Returns the SQL date time sub.
	 *
	 * @return the sqlDateTimeSub
	 */
	public int getSqlDateTimeSub() {
		return sqlDateTimeSub;
	}

	/**
	 * Sets the SQL date time sub.
	 *
	 * @param sqlDateTimeSub the sqlDateTimeSub to set
	 */
	public void setSqlDateTimeSub(int sqlDateTimeSub) {
		this.sqlDateTimeSub = sqlDateTimeSub;
	}

	/**
	 * Returns the maximum character data length in bytes.
	 *
	 * @return the charOctetLenght
	 */
	public int getCharOctetLenght() {
		return charOctetLenght;
	}

	/**
	 * Sets the maximum character data length in bytes.
	 *
	 * @param charOctetLenght the charOctetLenght to set
	 */
	public void setCharOctetLenght(int charOctetLenght) {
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
	 * Returns the ISO nullability text reported by the driver.
	 *
	 * @return the isoNullable
	 */
	public String getIsoNullable() {
		return isoNullable;
	}

	/**
	 * Sets the ISO nullability text reported by the driver.
	 *
	 * @param isoNullable the isoNullable to set
	 */
	public void setIsoNullable(String isoNullable) {
		this.isoNullable = isoNullable;
	}

	/**
	 * Returns the catalog of the referenced table.
	 *
	 * @return the scopeCatalog
	 */
	public String getScopeCatalog() {
		return scopeCatalog;
	}

	/**
	 * Sets the catalog of the referenced table.
	 *
	 * @param scopeCatalog the scopeCatalog to set
	 */
	public void setScopeCatalog(String scopeCatalog) {
		this.scopeCatalog = scopeCatalog;
	}

	/**
	 * Returns the schema of the referenced table.
	 *
	 * @return the scopeSchema
	 */
	public String getScopeSchema() {
		return scopeSchema;
	}

	/**
	 * Sets the schema of the referenced table.
	 *
	 * @param scopeSchema the scopeSchema to set
	 */
	public void setScopeSchema(String scopeSchema) {
		this.scopeSchema = scopeSchema;
	}

	/**
	 * Returns the referenced table name.
	 *
	 * @return the scopeTable
	 */
	public String getScopeTable() {
		return scopeTable;
	}

	/**
	 * Sets the referenced table name.
	 *
	 * @param scopeTable the scopeTable to set
	 */
	public void setScopeTable(String scopeTable) {
		this.scopeTable = scopeTable;
	}

	/**
	 * Returns the JDBC type code for the source type.
	 *
	 * @return the sourceDataType
	 */
	public short getSourceDataType() {
		return sourceDataType;
	}

	/**
	 * Sets the JDBC type code for the source type.
	 *
	 * @param sourceDataType the sourceDataType to set
	 */
	public void setSourceDataType(short sourceDataType) {
		this.sourceDataType = sourceDataType;
	}

	/**
	 * Returns the autoincrement.
	 *
	 * @return the autoincrement
	 */
	public String getAutoincrement() {
		return autoincrement;
	}

	/**
	 * Sets the autoincrement.
	 *
	 * @param autoincrement the autoincrement to set
	 */
	public void setAutoincrement(String autoincrement) {
		this.autoincrement = autoincrement;
	}

	/**
	 * Returns the generated column.
	 *
	 * @return the generatedColumn
	 */
	public String getGeneratedColumn() {
		return generatedColumn;
	}

	/**
	 * Sets the generated column.
	 *
	 * @param generatedColumn the generatedColumn to set
	 */
	public void setGeneratedColumn(String generatedColumn) {
		this.generatedColumn = generatedColumn;
	}

	/**
	 * Returns the declared column size.
	 *
	 * @return the columnSize
	 */
	public int getColumnSize() {
		return columnSize;
	}

	/**
	 * Sets the declared column size.
	 *
	 * @param columnSize the columnSize to set
	 */
	public void setColumnSize(int columnSize) {
		this.columnSize = columnSize;
	}

	/**
	 * Returns the standard JDBC type resolved from the driver code when this column was built.
	 *
	 * @return resolved type, or {@code null} if no JDBC type has been assigned
	 */
	public JDBCType getJdbcType() {
		return jdbcType;
	}

	/**
	 * Sets the JDBC type.
	 *
	 * @param jdbcType the jdbcType to set
	 */
	public void setJdbcType(JDBCType jdbcType) {
		this.jdbcType = jdbcType;
	}

	/**
	 * Returns the column label.
	 *
	 * @return the columnLabel
	 */
	public String getColumnLabel() {
		return columnLabel;
	}

	/**
	 * Sets the column label.
	 *
	 * @param columnLabel the columnLabel to set
	 */
	public void setColumnLabel(String columnLabel) {
		this.columnLabel = columnLabel;
	}

	/**
	 * Returns the class name.
	 *
	 * @return the className
	 */
	public String getClassName() {
		return className;
	}

	/**
	 * Sets the class name.
	 *
	 * @param className the className to set
	 */
	public void setClassName(String className) {
		this.className = className;
	}

	/**
	 * Returns the privileges.
	 *
	 * @return the privileges
	 */
	public List<Privilege> getPrivileges() {
		return privileges;
	}

	/**
	 * Sets the privileges.
	 *
	 * @param privileges the privileges to set
	 */
	public void setPrivileges(List<Privilege> privileges) {
		this.privileges = privileges;
	}

}
