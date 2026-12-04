package com.approok.provider.core.sql.objects;

import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import com.approok.provider.core.sql.QueryResult;
import com.approok.provider.core.sql.types.DBObjectType;
import com.approok.provider.core.sql.types.RefGenerationType;
import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonObject;

/**
 * Table metadata with optional columns and privileges. Populate the descriptor from
 * JDBC metadata while the underlying connection is still open.
 */
public class Table implements DBObject {

	/** Creates a table with default field values. */
	public Table() {
	}

	private String catalog;
	private String schemaName;
	private String name;

	/**
	 * table type. Typical types are "TABLE","VIEW", "SYSTEM TABLE", "GLOBAL
	 * TEMPORARY","LOCAL TEMPORARY", "ALIAS", "SYNONYM".
	 */
	private String tableType;

	/**
	 * explanatory comment on the table (may be null)
	 */
	private String remarks;
	private String typesSchema;
	private String typeName;

	private String typeCatalog;
	/**
	 * name of the designated"identifier" column of a typed table (may be null)
	 */
	private String selfReferencingColName;

	/**
	 * specifies how values in SELF_REFERENCING_COL_NAME are created. Values are
	 * "SYSTEM", "USER", "DERIVED". (may be null)
	 */
	private String refGeneration;

	private List<Privilege> privileges;

	/**
	 * Looks up a table through JDBC metadata and optionally loads its columns and privileges.
	 *
	 * @param context hosting AppRook context
	 * @param metaData metadata from an open connection
	 * @param schemaName JDBC schema name
	 * @param tableName table name
	 * @param initColumns whether to load column metadata
	 * @param initPrivileges whether to load table privileges
	 * @param handler callback for the table descriptor or a reported error
	 */
	public static void create(Context context, DatabaseMetaData metaData, String schemaName, String tableName,
			boolean initColumns, boolean initPrivileges, Handler<AsyncResult<Table>> handler) {
		context.runOnContext(r -> {
			try {

				List<JsonObject> tables;
				tables = QueryResult.create(metaData.getTables(schemaName, schemaName, tableName, null)).toJsonArray();
				if (tables.size() > 0) {

					Table table = Table.fromRawJson(tables.get(0));
					table.initColumns(
							metaData.getColumns(table.getCatalog(), table.getSchemaName(), table.getName(), null));
					table.initPrivileges(metaData);

					handler.handle(Future.succeededFuture(table));
				} else {
					handler.handle(Future.failedFuture(
							new Exception("No matching database object found for the specified schema and table name ,"
									+ "returns results only for the following types of objects \"TABLE\",\"VIEW\", \"SYSTEM TABLE\", \"GLOBAL TEMPORARY\",\"LOCAL TEMPORARY\", \"ALIAS\", \"SYNONYM\"")));

				}
			} catch (SQLException e) {
				handler.handle(Future.failedFuture(e));
			}
		});
	}

	private List<Column> columns;

	/**
	 * Maps a JDBC table metadata row into a descriptor. The source supplies the uppercase
	 * JDBC column labels used in {@link DatabaseMetaData#getTables}.
	 * @param jsonObject one metadata row
	 * @return the descriptor, or null after a conversion failure
	 */
	public static Table fromRawJson(JsonObject jsonObject) {

		try {
			Table table = new Table();
			table.setCatalog(jsonObject.getString("TABLE_CAT"));
			table.setSchemaName(
					jsonObject.getString("TABLE_SCHEM").isBlank() ? "" : jsonObject.getString("TABLE_SCHEM"));
			table.setName(jsonObject.getString("TABLE_NAME").isBlank() ? "" : jsonObject.getString("TABLE_NAME"));
			table.setTableType(jsonObject.getString("TABLE_TYPE").isBlank() ? "" : jsonObject.getString("TABLE_TYPE"));
			table.setRemarks(jsonObject.getString("REMARKS").isBlank() ? "" : jsonObject.getString("REMARKS"));
			table.setTypeCatalog(jsonObject.getString("TYPE_CAT").isBlank() ? "" : jsonObject.getString("TYPE_CAT"));
			table.setTypesSchema(
					jsonObject.getString("TYPE_SCHEM").isBlank() ? "" : jsonObject.getString("TYPE_SCHEM"));
			table.setTypeName(jsonObject.getString("TYPE_NAME").isBlank() ? "" : jsonObject.getString("TYPE_NAME"));
			table.setSelfReferencingColName(jsonObject.getString("SELF_REFERENCING_COL_NAME").isBlank() ? ""
					: jsonObject.getString("SELF_REFERENCING_COL_NAME"));
			table.setRefGeneration(
					jsonObject.getString("REF_GENERATION").isBlank() ? "" : jsonObject.getString("REF_GENERATION"));

			return table;
		} catch (Exception e) {
			e.printStackTrace();
			return null;
		}
	}

	/**
	 * Initialize all columns from ResultSet
	 * 
	 * @param resultSet {@code Connection.getMetaData().getColumns(..)}
	 */
	public void initColumns(ResultSet resultSet) {
		try {
			setColumns(new ArrayList<>());
			QueryResult.create(resultSet).toJsonArray().forEach(json -> {
				getColumns().add(Column.fromRawJson(json));
			});

		} catch (Exception e) {
			e.printStackTrace();
		}
	}

	/**
	 * Loads table privilege rows using the stored catalog, schema and table name.
	 * @param metaData metadata from the open source connection
	 */
	public void initPrivileges(DatabaseMetaData metaData) {
		try {
			QueryResult queryResult = QueryResult
					.create(metaData.getTablePrivileges(getCatalog(), getSchemaName(), getName()));

			if (getPrivileges() == null) {
				setPrivileges(new ArrayList<Privilege>());
			}

			queryResult.toJsonArray().forEach(qr -> {
				getPrivileges().add(Privilege.fromRawJson(qr));
			});

			QueryResult queryResultColunPrivileges = QueryResult
					.create(metaData.getColumnPrivileges(getCatalog(), getSchemaName(), getName(), null));

			List<JsonObject> privileges = queryResultColunPrivileges.toJsonArray();
			if (privileges.size() > 0) {
				getColumns().forEach(column -> {

					privileges.stream().filter(p -> p.getString("COLUMN_NAME").equals(column.getColumnName()))
							.collect(Collectors.toList()).forEach(columnPv -> {
								column.getPrivileges().add(Privilege.fromRawJson(columnPv));
							});

				});
			}

			setPrivileges(getPrivileges().stream().distinct().collect(Collectors.toList()));

		} catch (Exception e) {
			e.printStackTrace();
		}
	}

	@Override
	public DBObjectType getType() {
		return DBObjectType.TABLE;
	}

	/**
	 * Returns the name.
	 *
	 * @return the name
	 */
	public String getName() {
		return name;
	}

	/**
	 * Sets the name.
	 *
	 * @param name the name to set
	 */
	public void setName(String name) {
		this.name = name;
	}

	/**
	 * Returns the JDBC schema name.
	 *
	 * @return the schemaName
	 */
	public String getSchemaName() {
		return schemaName;
	}

	/**
	 * Sets the JDBC schema name.
	 *
	 * @param schemaName the schemaName to set
	 */
	public void setSchemaName(String schemaName) {
		this.schemaName = schemaName;
	}

	/**
	 * Returns the table type.
	 *
	 * @return the tableType
	 */
	public String getTableType() {
		return tableType;
	}

	/**
	 * Sets the table type.
	 *
	 * @param tableType the tableType to set
	 */
	public void setTableType(String tableType) {
		this.tableType = tableType;
	}

	/**
	 * Returns the catalog.
	 *
	 * @return the catalog
	 */
	public String getCatalog() {
		return catalog;
	}

	/**
	 * Sets the catalog.
	 *
	 * @param catalog the catalog to set
	 */
	public void setCatalog(String catalog) {
		this.catalog = catalog;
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
	 * Returns the types schema.
	 *
	 * @return the typesSchema
	 */
	public String getTypesSchema() {
		return typesSchema;
	}

	/**
	 * Sets the types schema.
	 *
	 * @param typesSchema the typesSchema to set
	 */
	public void setTypesSchema(String typesSchema) {
		this.typesSchema = typesSchema;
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
	 * Returns the self referencing col name.
	 *
	 * @return the selfReferencingColName
	 */
	public String getSelfReferencingColName() {
		return selfReferencingColName;
	}

	/**
	 * Sets the self referencing col name.
	 *
	 * @param selfReferencingColName the selfReferencingColName to set
	 */
	public void setSelfReferencingColName(String selfReferencingColName) {
		this.selfReferencingColName = selfReferencingColName;
	}

	/**
	 * Returns the ref generation.
	 *
	 * @return the refGeneration
	 */
	public RefGenerationType getRefGeneration() {
		return RefGenerationType
				.valueOf(refGeneration.isBlank() || refGeneration.isEmpty() ? RefGenerationType.UNKNOWN.toString()
						: refGeneration);
	}

	/**
	 * Sets the ref generation.
	 *
	 * @param refGeneration the refGeneration to set
	 */
	public void setRefGeneration(String refGeneration) {
		this.refGeneration = refGeneration;
	}

	/**
	 * Returns the type catalog.
	 *
	 * @return the typeCatalog
	 */
	public String getTypeCatalog() {
		return typeCatalog;
	}

	/**
	 * Sets the type catalog.
	 *
	 * @param typeCatalog the typeCatalog to set
	 */
	public void setTypeCatalog(String typeCatalog) {
		this.typeCatalog = typeCatalog;
	}

	/**
	 * Returns the columns.
	 *
	 * @return the columns
	 */
	public List<Column> getColumns() {
		return columns;
	}

	/**
	 * Sets the columns.
	 *
	 * @param columns the columns to set
	 */
	public void setColumns(List<Column> columns) {
		this.columns = columns;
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
