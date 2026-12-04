package com.approok.provider.core.sql.objects;

import java.util.List;

import com.approok.core.json.JsonObject;
import com.approok.provider.core.sql.types.DBObjectType;

/**
 * JDBC catalog and schema names with optional collections of discovered tables and routines.
 * The raw metadata factory sets the names. A caller can attach results from further lookups.
 */
public class Schema implements DBObject {

	/** Creates a schema with default field values. */
	public Schema() {
	}

	private String CatalogName;
	private String SchemaName;

	private List<Table> tables;

	private List<Procedure> procedures;

	private List<Function> functions;

	/** {@inheritDoc} */
	public DBObjectType getType() {
		return DBObjectType.SCHEMA;
	}

	/**
	 * Maps a JDBC schema metadata row to a schema descriptor.
	 *
	 * @param jsonObject metadata row providing {@code TABLE_CATALOG} and {@code TABLE_SCHEM}
	 * @return mapped schema, or {@code null} if mapping fails
	 */
	public static Schema fromRawJson(JsonObject jsonObject) {

		try {
			Schema schema = new Schema();
			schema.setCatalogName(jsonObject.getString("TABLE_CAT"));
			schema.setSchemaName(jsonObject.getString("TABLE_CAT"));
			return schema;
		} catch (Exception e) {
			e.printStackTrace();
			return null;
		}
	}

	/**
	 * Returns the JDBC schema name.
	 *
	 * @return the schemaName
	 */
	public String getSchemaName() {
		return SchemaName;
	}

	/**
	 * Sets the JDBC schema name.
	 *
	 * @param schemaName the schemaName to set
	 */
	public void setSchemaName(String schemaName) {
		SchemaName = schemaName;
	}

	/**
	 * Returns the JDBC catalog name.
	 *
	 * @return the catalogName
	 */
	public String getCatalogName() {
		return CatalogName;
	}

	/**
	 * Sets the JDBC catalog name.
	 *
	 * @param catalogName the catalogName to set
	 */
	public void setCatalogName(String catalogName) {
		CatalogName = catalogName;
	}

	/**
	 * Returns the tables.
	 *
	 * @return the tables
	 */
	public List<Table> getTables() {
		return tables;
	}

	/**
	 * Sets the tables.
	 *
	 * @param tables the tables to set
	 */
	public void setTables(List<Table> tables) {
		this.tables = tables;
	}

	/**
	 * Returns the procedures.
	 *
	 * @return the procedures
	 */
	public List<Procedure> getProcedures() {
		return procedures;
	}

	/**
	 * Sets the procedures.
	 *
	 * @param procedures the procedures to set
	 */
	public void setProcedures(List<Procedure> procedures) {
		this.procedures = procedures;
	}

	/**
	 * Returns the functions.
	 *
	 * @return the functions
	 */
	public List<Function> getFunctions() {
		return functions;
	}

	/**
	 * Sets the functions.
	 *
	 * @param functions the functions to set
	 */
	public void setFunctions(List<Function> functions) {
		this.functions = functions;
	}

}
