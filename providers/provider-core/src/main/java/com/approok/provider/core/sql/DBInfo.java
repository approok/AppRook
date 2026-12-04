package com.approok.provider.core.sql;

import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonObject;
import com.approok.provider.core.sql.objects.Function;
import com.approok.provider.core.sql.objects.Procedure;
import com.approok.provider.core.sql.objects.Schema;
import com.approok.provider.core.sql.objects.Table;
import com.approok.provider.core.sql.types.SQLDrivers;

/** Detached database metadata read sequentially from one borrowed connection. */
public class DBInfo {
    private List<Schema> schemas = new ArrayList<>();

    /** Creates an empty database description. */
    public DBInfo() { }

    /**
     * Reads metadata on the JDBC executor and delivers one result. The caller must retain
     * the metadata connection until this callback; SQLProvider.getDBInfo handles that lifetime.
     *
     * @param context hosting AppRook context
     * @param metadata metadata for this operation
     * @param catalog catalog for this operation
     * @param schema schema for this operation
     * @param tables whether tables is enabled
     * @param programmable whether programmable is enabled
     * @param columns whether columns is enabled
     * @param privileges whether privileges is enabled
     * @param handler callback that receives the db info result or a reported failure
     */
    public static void fromMetaData(Context context, DatabaseMetaData metadata, String catalog, String schema,
            boolean tables, boolean programmable, boolean columns, boolean privileges,
            Handler<AsyncResult<DBInfo>> handler) {
        SQLExecutors.JDBC.execute(() -> {
            AsyncResult<DBInfo> result;
            try { result = Future.succeededFuture(read(metadata, catalog, schema, tables, programmable, columns, privileges)); }
            catch (Throwable error) { result = Future.failedFuture(error); }
            SQLExecutors.deliver(handler, result);
        });
    }

    /** Reads selected metadata without scheduling parallel calls on the same JDBC connection. */
    static DBInfo read(DatabaseMetaData metadata, String catalog, String schemaName, boolean tables,
            boolean programmable, boolean columns, boolean privileges) throws SQLException {
        DBInfo info = new DBInfo();
        if (schemaName != null) {
            Schema schema = new Schema(); schema.setCatalogName(catalog); schema.setSchemaName(schemaName); info.addSchema(schema);
        } else info.schemas = getSchemas(metadata);
        for (Schema schema : info.schemas) {
            if (tables) schema.setTables(readTables(metadata, schema.getCatalogName(), schema.getSchemaName(), columns, privileges));
            if (programmable) {
                schema.setProcedures(initProcedures(metadata, schema.getCatalogName(), schema.getSchemaName()));
                schema.setFunctions(initFunctions(metadata, schema.getCatalogName(), schema.getSchemaName()));
            }
        }
        return info;
    }

    /** Reads schemas, falling back to catalogs for drivers without schema rows. */
    private static List<Schema> getSchemas(DatabaseMetaData metadata) throws SQLException {
        List<Schema> result = new ArrayList<>();
        try (ResultSet rows = metadata.getSchemas()) {
            while (rows.next()) {
                Schema schema = new Schema(); schema.setSchemaName(rows.getString("TABLE_SCHEM"));
                schema.setCatalogName(rows.getString("TABLE_CATALOG")); result.add(schema);
            }
        }
        if (result.isEmpty()) try (ResultSet rows = metadata.getCatalogs()) {
            while (rows.next()) {
                Schema schema = new Schema(); schema.setCatalogName(rows.getString("TABLE_CAT")); result.add(schema);
            }
        }
        return result;
    }

    /**
     * Reads table descriptions using the legacy catalog/schema selection.
     *
     * @param metadata metadata for this operation
     * @param schema schema for this operation
     * @param columns whether columns is enabled
     * @param privileges whether privileges is enabled
     * @return collection of init tables
     */
    public static List<Table> initTables(DatabaseMetaData metadata, String schema, boolean columns, boolean privileges) {
        try { return readTables(metadata, schema, schema, columns, privileges); }
        catch (SQLException error) { throw new IllegalStateException("Cannot read tables", error); }
    }

    /** Reads table rows and closes metadata cursors after optional column/privilege initialization. */
    private static List<Table> readTables(DatabaseMetaData metadata, String catalog, String schema,
            boolean columns, boolean privileges) throws SQLException {
        List<Table> result = new ArrayList<>();
        try (QueryResult rows = QueryResult.create(metadata.getTables(catalog, schema, null, null))) {
            for (JsonObject row : rows.toJsonArray()) {
                // Legacy Table.fromRawJson requires non-null optional text properties.
                for (String key : List.of("TABLE_SCHEM", "TABLE_NAME", "TABLE_TYPE", "REMARKS", "TYPE_CAT",
                        "TYPE_SCHEM", "TYPE_NAME", "SELF_REFERENCING_COL_NAME", "REF_GENERATION"))
                    if (row.getString(key) == null) row.put(key, "");
                Table table = Objects.requireNonNull(Table.fromRawJson(row), "Cannot convert metadata table");
                if (columns) try (ResultSet values = metadata.getColumns(table.getCatalog(), table.getSchemaName(), table.getName(), null)) {
                    table.initColumns(values);
                }
                if (privileges) table.initPrivileges(metadata);
                result.add(table);
            }
        }
        return result;
    }

    /**
     * Reads functions and their columns; driver failures are propagated as metadata errors.
     *
     * @param metadata metadata for this operation
     * @param catalog catalog for this operation
     * @param schema schema for this operation
     * @return collection of init functions
     */
    public static List<Function> initFunctions(DatabaseMetaData metadata, String catalog, String schema) {
        List<Function> result = new ArrayList<>();
        try (QueryResult rows = QueryResult.create(metadata.getFunctions(catalog, schema, null))) {
            for (JsonObject row : rows.toJsonArray()) {
                Function function = Objects.requireNonNull(Function.fromRawJson(row), "Cannot convert function metadata");
                try (ResultSet columns = metadata.getFunctionColumns(catalog, schema, function.getFunctionName(), null)) {
                    function.initColumns(columns);
                }
                result.add(function);
            }
            return result;
        } catch (SQLException error) { throw new IllegalStateException("Cannot read functions", error); }
    }

    /**
     * Reads procedures and their columns, retaining the existing MySQL procedure filter.
     *
     * @param metadata metadata for this operation
     * @param catalog catalog for this operation
     * @param schema schema for this operation
     * @return collection of init procedures
     */
    public static List<Procedure> initProcedures(DatabaseMetaData metadata, String catalog, String schema) {
        List<Procedure> result = new ArrayList<>();
        try (QueryResult rows = QueryResult.create(metadata.getProcedures(catalog, schema, null))) {
            for (JsonObject row : rows.toJsonArray()) {
                if (SQLDrivers.MySQL.value.equals(metadata.getDriverName()) && !Integer.valueOf(1).equals(row.getInteger("PROCEDURE_TYPE"))) continue;
                Procedure procedure = Objects.requireNonNull(Procedure.fromRawJson(row), "Cannot convert procedure metadata");
                try (ResultSet columns = metadata.getProcedureColumns(catalog, schema, procedure.getProcedureName(), null)) {
                    procedure.initColumns(columns);
                }
                result.add(procedure);
            }
            return result;
        } catch (SQLException error) { throw new IllegalStateException("Cannot read procedures", error); }
    }

    /**
     * Adds one schema to this detached description.
     *
     * @param schema schema for this operation
     */
    public void addSchema(Schema schema) { if (schemas == null) schemas = new ArrayList<>(); schemas.add(schema); }
    /**
     * Returns collected schemas; an empty database returns an empty list.
     *
     * @return the schemas
     */
    public List<Schema> getSchemas() { return schemas; }
    /**
     * Replaces the collected schema list.
     *
     * @param value new schemas
     */
    public void setSchemas(List<Schema> value) { schemas = value; }
}
