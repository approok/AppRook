package com.approok.provider.core.sql.objects;

import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import com.approok.provider.core.sql.QueryResult;
import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonObject;
import com.approok.provider.core.sql.types.DBObjectType;
import com.approok.provider.core.sql.types.ProgrammableColumnTypes;;

/**
 * Mutable JDBC metadata for a stored procedure. After resolving a procedure, use its
 * parameter, result column and return-column collections to inspect the reported signature.
 */
public class Procedure implements DBObject {

	/** Creates a procedure with default field values. */
	public Procedure() {
	}

	/**
	 * procedure catalog (may be null)
	 */
	private String procedureCatalog;
	/**
	 * procedure schema (may be null)
	 */
	private String procedureSchema;
	/**
	 * procedure name
	 */
	private String procedureName;

	/**
	 * Explanatory comment on the procedure
	 */
	private String remarks;

	/**
	 * String for enum type {@link DBObjectType} kind of procedure:
	 * <ul>
	 * <li>procedureResultUnknown - Cannot determine if a return value will be
	 * returned</li>
	 * <li>procedureNoResult - Does not return a return value</li>
	 * <li>procedureReturnsResult - Returns a return value</li>
	 * </ul>
	 */
	private String procedureType;

	/**
	 * The name which uniquely identifies this procedure within its schema.
	 */
	private String specificName;

	/**
	 * Parameters consists of IN, OUT and INOUT columns
	 * {@link ProgrammableColumnTypes}
	 */
	private List<ProcedureColumn> parameters = new ArrayList<ProcedureColumn>();

	private List<ProcedureColumn> columns = new ArrayList<ProcedureColumn>();

	private ProcedureColumn returnColumn;

	/**
	 * Converts the jsonObject defined as below to the Procedure
	 * <ul>
	 * <li>1.PROCEDURE_CAT String => procedure catalog (may be null)</li>
	 * <li>2.PROCEDURE_SCHEM String => procedure schema (may be null)</li>
	 * <li>3.PROCEDURE_NAME String => procedure name</li>
	 * <li>4.REMARKS String => explanatory comment on the procedure</li>
	 * <li>5.PROCEDURE_TYPE short => kind of procedure:
	 * <ul>
	 * <li>procedureResultUnknown - Cannot determine if a return value will be
	 * returned</li>
	 * <li>procedureNoResult - Does not return a return value</li>
	 * <li>procedureReturnsResult - Returns a return value</li>
	 * </ul>
	 * </li>
	 * <li>6.SPECIFIC_NAME String => The name which uniquely identifies this
	 * procedure within its schema</li>
	 * </ul>
	 *
	 * @param jsonObject JSON object containing the input fields
	 * @return the resulting procedure
	 */
	public static Procedure fromRawJson(JsonObject jsonObject) {

		try {
			Procedure procedure = new Procedure();
			procedure.setProcedureCatalog(jsonObject.getString("PROCEDURE_CAT"));
			procedure.setProcedureSchema(
					jsonObject.getString("PROCEDURE_SCHEM").isBlank() ? "" : jsonObject.getString("PROCEDURE_SCHEM"));
			procedure.setProcedureName(
					jsonObject.getString("PROCEDURE_NAME").isBlank() ? "" : jsonObject.getString("PROCEDURE_NAME"));
			procedure.setRemarks(jsonObject.getString("REMARKS").isBlank() ? "" : jsonObject.getString("REMARKS"));
			procedure.setProcedureType(
					jsonObject.getString("PROCEDURE_TYPE").isBlank() ? "" : jsonObject.getString("PROCEDURE_TYPE"));
			procedure.setSpecificName(
					jsonObject.getString("SPECIFIC_NAME").isBlank() ? "" : jsonObject.getString("SPECIFIC_NAME"));
			return procedure;
		} catch (Exception e) {
			e.printStackTrace();
			return null;
		}
	}

	/**
	 * Schedules a JDBC procedure lookup on the supplied context and populates the first match
	 * with its reported procedure columns. Keep the metadata connection usable until completion.
	 *
	 * @param context context on which the metadata call runs
	 * @param metaData metadata of an open JDBC connection
	 * @param catalogName reserved catalog argument in this lookup
	 * @param schemaName value passed as both JDBC catalog and schema pattern
	 * @param procedureName JDBC procedure name pattern
	 * @param handler receives the first match, a missing-procedure failure or a SQL failure
	 */
	public static void create(Context context, DatabaseMetaData metaData, String catalogName, String schemaName,
			String procedureName, Handler<AsyncResult<Procedure>> handler) {
		context.runOnContext(r -> {
			try {

				List<JsonObject> procedures;
				procedures = QueryResult.create(metaData.getProcedures(schemaName, schemaName, procedureName))
						.toJsonArray();
				if (procedures.size() > 0) {
					Procedure procedure = Procedure.fromRawJson(procedures.get(0));
					procedure.initColumns(metaData.getProcedureColumns(procedure.getProcedureCatalog(),
							procedure.getProcedureSchema(), procedure.getProcedureName(), null));
					handler.handle(Future.succeededFuture(procedure));
				} else {
					handler.handle(Future.failedFuture(new Exception(
							"No matching database object found for the specified schema and procedureName  ,"
									+ "returns results only for the following types of objects \"PROCEDURE")));

				}
			} catch (SQLException e) {
				handler.handle(Future.failedFuture(e));
			}
		});
	}

	/**
	 * Reads procedure column metadata, collecting input and output parameters, result columns,
	 * and the return descriptor. Conversion exceptions are printed and can leave partial metadata.
	 *
	 * @param resultSet result from {@link DatabaseMetaData#getProcedureColumns(String, String, String, String)}
	 */
	public void initColumns(ResultSet resultSet) {
		try {
			setColumns(new ArrayList<ProcedureColumn>());
			QueryResult.create(resultSet).toJsonArray().forEach(json -> {
				ProcedureColumn column = ProcedureColumn.fromRawJson(json);

				switch ((int) column.getColumnType()) {
				case ProgrammableColumnTypes.IN, ProgrammableColumnTypes.INOUT, ProgrammableColumnTypes.OUT -> {
					getParameters().add(column);
				}
				case ProgrammableColumnTypes.UNKNOWN, ProgrammableColumnTypes.RESULT -> {
					getColumns().add(column);
				}
				case ProgrammableColumnTypes.RETURN -> {
					returnColumn = column;
				}
				}

			});

		} catch (Exception e) {
			e.printStackTrace();
		}
	}

	/** {@inheritDoc} */
	@Override
	public DBObjectType getType() {
		return DBObjectType.PROCEDURE_NO_RESULT;
	}

	/**
	 * Returns the procedure catalog.
	 *
	 * @return the procedureCatalog
	 */
	public String getProcedureCatalog() {
		return procedureCatalog;
	}

	/**
	 * Sets the procedure catalog.
	 *
	 * @param procedureCatalog the procedureCatalog to set
	 */
	public void setProcedureCatalog(String procedureCatalog) {
		this.procedureCatalog = procedureCatalog;
	}

	/**
	 * Returns the procedure schema.
	 *
	 * @return the procedureSchema
	 */
	public String getProcedureSchema() {
		return procedureSchema;
	}

	/**
	 * Sets the procedure schema.
	 *
	 * @param procedureSchema the procedureSchema to set
	 */
	public void setProcedureSchema(String procedureSchema) {
		this.procedureSchema = procedureSchema;
	}

	/**
	 * Returns the procedure name.
	 *
	 * @return the procedureName
	 */
	public String getProcedureName() {
		return procedureName;
	}

	/**
	 * Sets the procedure name.
	 *
	 * @param procedureName the procedureName to set
	 */
	public void setProcedureName(String procedureName) {
		this.procedureName = procedureName;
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
	 * Returns the procedure type.
	 *
	 * @return the procedureType
	 */
	public String getProcedureType() {
		return procedureType;
	}

	/**
	 * Sets the procedure type.
	 *
	 * @param procedureType the procedureType to set
	 */
	public void setProcedureType(String procedureType) {
		this.procedureType = procedureType;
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
	 * Returns the columns.
	 *
	 * @return the columns
	 */
	public List<ProcedureColumn> getColumns() {
		return columns;
	}

	/**
	 * Sets the columns.
	 *
	 * @param columns the columns to set
	 */
	public void setColumns(List<ProcedureColumn> columns) {
		this.columns = columns;
	}

	/**
	 * Returns the parameters.
	 *
	 * @return the parameters
	 */
	public List<ProcedureColumn> getParameters() {
		return parameters;
	}

	/**
	 * Sets the parameters.
	 *
	 * @param parameters the parameters to set
	 */
	public void setParameters(List<ProcedureColumn> parameters) {
		this.parameters = parameters;
	}

	/**
	 * Returns the return column.
	 *
	 * @return the returnColumn
	 */
	public ProcedureColumn getReturnColumn() {
		return returnColumn;
	}

	/**
	 * Sets the return column.
	 *
	 * @param returnColumn the returnColumn to set
	 */
	public void setReturnColumn(ProcedureColumn returnColumn) {
		this.returnColumn = returnColumn;
	}

}
