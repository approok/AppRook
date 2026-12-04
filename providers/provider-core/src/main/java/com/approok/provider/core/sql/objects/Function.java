package com.approok.provider.core.sql.objects;

import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import com.approok.provider.core.sql.QueryResult;
import com.approok.provider.core.sql.types.DBObjectType;
import com.approok.provider.core.sql.types.ProgrammableColumnTypes;
import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonObject;

/**
 * Metadata descriptor for a database function, including its schema, routine name
 * and the specific name used to distinguish overloads.
 */
public class Function implements DBObject {

	/** Creates a function with default field values. */
	public Function() {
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
	private String functionType;

	/**
	 * The name which uniquely identifies this procedure within its schema.
	 */
	private String specificName;

	/**
	 * Parameters consists of IN, OUT and INOUT columns
	 * {@link ProgrammableColumnTypes}
	 */
	private List<FunctionColumn> parameters = new ArrayList<FunctionColumn>();

	private List<FunctionColumn> columns = new ArrayList<FunctionColumn>();

	private FunctionColumn returnColumn;

	/**
	 * Maps a JDBC function metadata row into a descriptor. Missing optional text fields
	 * are represented as empty strings except the catalog, which can remain null.
	 * @param jsonObject metadata row with JDBC function column labels
	 * @return the function descriptor, or null after a conversion failure
	 */
	public static Function fromRawJson(JsonObject jsonObject) {
		try {
			Function procedure = new Function();
			procedure.setFunctionCatalog(jsonObject.getString("FUNCTION_CAT"));
			procedure.setFunctionSchema(
					jsonObject.getString("FUNCTION_SCHEM") == null ? "" : jsonObject.getString("FUNCTION_SCHEM"));
			procedure.setFunctionName(
					jsonObject.getString("FUNCTION_NAME") == null ? "" : jsonObject.getString("FUNCTION_NAME"));
			procedure.setRemarks(jsonObject.getString("REMARKS") == null ? "" : jsonObject.getString("REMARKS"));
			procedure.setFunctionType(
					jsonObject.getString("FUNCTION_TYPE") == null ? "" : jsonObject.getString("FUNCTION_TYPE"));
			procedure.setSpecificName(
					jsonObject.getString("SPECIFIC_NAME") == null ? "" : jsonObject.getString("SPECIFIC_NAME"));
			return procedure;
		} catch (Exception e) {
			e.printStackTrace();
			return null;
		}
	}

	/**
	 * Looks up JDBC function metadata and populates its reported columns.
	 *
	 * @param context hosting AppRook context
	 * @param metaData metadata from an open connection
	 * @param catalogName JDBC catalog name
	 * @param schemaName JDBC schema name
	 * @param functionName JDBC function name pattern
	 * @param handler callback for the function descriptor or a reported error
	 */
	public static void create(Context context, DatabaseMetaData metaData, String catalogName, String schemaName,
			String functionName, Handler<AsyncResult<Function>> handler) {
		context.runOnContext(r -> {
			try {

				List<JsonObject> functions = QueryResult
						.create(metaData.getFunctions(schemaName, schemaName, functionName)).toJsonArray();
				if (functions.size() > 0) {
					Function function = Function.fromRawJson(functions.get(0));
					function.initColumns(metaData.getProcedureColumns(function.getFunctionCatalog(),
							function.getFunctionSchema(), function.getFunctionName(), null));
					handler.handle(Future.succeededFuture(function));
				} else {
					handler.handle(Future.failedFuture(new Exception(
							"No matching database object found for the specified schema and functionName  ,"
									+ "returns results only for the following types of objects \"FUNCTION")));

				}
			} catch (SQLException e) {
				handler.handle(Future.failedFuture(e));
			}
		});
	}

	/**
	 * Initialize all procedure columns from ResultSet
	 * 
	 * @param resultSet {@code Connection.getMetaData().getColumns(..)}
	 */
	public void initColumns(ResultSet resultSet) {
		try {
			setColumns(new ArrayList<FunctionColumn>());
			QueryResult.create(resultSet).toJsonArray().forEach(json -> {
				FunctionColumn column = FunctionColumn.fromRawJson(json);

				switch ((int) column.getColumnType()) {
				case ProgrammableColumnTypes.IN, ProgrammableColumnTypes.INOUT, ProgrammableColumnTypes.OUT -> {
					getParameters().add(column);
				}
				case ProgrammableColumnTypes.UNKNOWN, ProgrammableColumnTypes.RESULT -> {
					getColumns().add(column);
				}
				case ProgrammableColumnTypes.RETURN -> {
					setReturnColumn(column);
				}
				}

			});

		} catch (Exception e) {
			e.printStackTrace();
		}
	}

	@Override
	public DBObjectType getType() {
		return DBObjectType.FUNCTION_RESULT_UNKNOWN;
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
	public List<FunctionColumn> getColumns() {
		return columns;
	}

	/**
	 * Sets the columns.
	 *
	 * @param columns the columns to set
	 */
	public void setColumns(List<FunctionColumn> columns) {
		this.columns = columns;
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

	/**
	 * Returns the function type.
	 *
	 * @return the functionType
	 */
	public String getFunctionType() {
		return functionType;
	}

	/**
	 * Sets the function type.
	 *
	 * @param functionType the functionType to set
	 */
	public void setFunctionType(String functionType) {
		this.functionType = functionType;
	}

	/**
	 * Returns the parameters.
	 *
	 * @return the parameters
	 */
	public List<FunctionColumn> getParameters() {
		return parameters;
	}

	/**
	 * Sets the parameters.
	 *
	 * @param parameters the parameters to set
	 */
	public void setParameters(List<FunctionColumn> parameters) {
		this.parameters = parameters;
	}

	/**
	 * Returns the return column.
	 *
	 * @return the returnColumn
	 */
	public FunctionColumn getReturnColumn() {
		return returnColumn;
	}

	/**
	 * Sets the return column.
	 *
	 * @param returnColumn the returnColumn to set
	 */
	public void setReturnColumn(FunctionColumn returnColumn) {
		this.returnColumn = returnColumn;
	}

}
