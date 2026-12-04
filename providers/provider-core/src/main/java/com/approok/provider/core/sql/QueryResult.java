package com.approok.provider.core.sql;

import java.sql.*;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import org.apache.commons.lang3.StringUtils;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.provider.core.sql.objects.Column;
import com.approok.provider.core.sql.types.ExecutionStatus;
import com.approok.provider.core.sql.types.LetterCaseType;
import com.approok.security.Cipher;

/**
 * Carries rows and column metadata from a query. Standalone materialized results can be
 * accessed after the callback without a JDBC lease. A cursor result owns JDBC resources
 * until {@link #close()}. Its first materialization supplies the cached row list.
 */
public class QueryResult implements AutoCloseable {
    private Column[] fields;
    private ResultSet resultSet;
    private int fetchSize;
    private long duration;
    private SQLOperationResult sqlOperationResult;
    private Runnable closeAction;
    /** JSON result set. */
    protected List<JsonObject> mJsonResultSet;

    /** Creates an empty result for frameworks that populate properties themselves. */
    public QueryResult() { }
    /**
     * Creates a cursor result and records execution status.
     *
     * @param rows rows for this operation
     * @param status status for this operation
     * @return the resulting query result
     */
    public static QueryResult create(ResultSet rows, ExecutionStatus status) {
        QueryResult result = create(rows);
        result.sqlOperationResult = SQLOperationResult.create(status, 0, "Query executed", 0);
        return result;
    }
    /**
     * Creates an empty materialized result with the supplied execution status.
     *
     * @param status status for this operation
     * @return the resulting query result
     */
    public static QueryResult create(ExecutionStatus status) {
        QueryResult result = new QueryResult(); result.mJsonResultSet = new ArrayList<>();
        result.sqlOperationResult = SQLOperationResult.create(status, 0, "Query result", 0); return result;
    }
    /**
     * Creates a cursor result and copies its column descriptions.
     *
     * @param rows rows for this operation
     * @return the resulting query result
     */
    public static QueryResult create(ResultSet rows) { return create(rows, 0L); }
    /**
     * Creates a cursor result with elapsed time in milliseconds.
     *
     * @param rows rows for this operation
     * @param duration duration for this operation
     * @return the resulting query result
     */
    public static QueryResult create(ResultSet rows, long duration) {
        QueryResult result = new QueryResult(); result.resultSet = Objects.requireNonNull(rows);
        result.duration = duration; result.initFields(); return result;
    }
    /**
     * Creates a cursor result with a fetch-size hint.
     *
     * @param rows rows for this operation
     * @param fetchSize fetch size for this operation
     * @return the resulting query result
     */
    public static QueryResult create(ResultSet rows, int fetchSize) {
        QueryResult result = create(rows); result.fetchSize = fetchSize; return result;
    }
    /**
     * Obtains metadata from a live cursor.
     * @return the driver's metadata
     * @throws SQLException if the result is detached or JDBC cannot provide metadata
     */
    public ResultSetMetaData getMetaData() throws SQLException {
        if (resultSet == null) throw new SQLException("This query result is detached from JDBC");
        return resultSet.getMetaData();
    }
    /** Copies column descriptions and fails immediately if metadata cannot be read. */
    private void initFields() {
        try {
            ResultSetMetaData metadata = resultSet.getMetaData(); fields = new Column[metadata.getColumnCount()];
            for (int i = 1; i <= fields.length; i++) fields[i - 1] = Column.fromMetaData(metadata, i);
        } catch (SQLException error) { throw new IllegalStateException("Cannot read query metadata", error); }
    }
    /**
     * Reads the live cursor once with the requested conversions. An already materialized
     * result returns its cached list.
     * @param fieldTypes type overrides by output label, possibly null
     * @param encryptedColumns column labels to decrypt, possibly null
     * @param cipher cipher used for decryption, possibly null
     * @param letterCase requested output label casing, possibly null
     * @return materialized rows
     * @throws IllegalStateException if reading or converting a row fails
     */
    public List<JsonObject> toJsonArray(JsonObject fieldTypes, List<String> encryptedColumns, Cipher cipher,
            LetterCaseType letterCase) {
        if (mJsonResultSet != null) return mJsonResultSet;
        if (resultSet == null) return List.of();
        try {
            List<JsonObject> rows = new ArrayList<>();
            ResultSetMetaData metadata = resultSet.getMetaData();
            while (resultSet.next()) {
                JsonObject row = new JsonObject();
                for (int i = 1; i <= metadata.getColumnCount(); i++) {
                    String name = metadata.getColumnLabel(i);
                    if (name == null || name.isEmpty()) name = metadata.getColumnName(i);
                    if (letterCase == LetterCaseType.LOWER) name = StringUtils.toRootLowerCase(name);
                    if (letterCase == LetterCaseType.UPPER) name = StringUtils.toRootUpperCase(name);
                    String type = fieldTypes != null && fieldTypes.containsKey(name)
                            ? fieldTypes.getString(name) : metadata.getColumnTypeName(i);
                    Object value = resultSet.getObject(i);
                    if (cipher != null && encryptedColumns != null && encryptedColumns.contains(name) && value != null)
                        value = new String(cipher.decrypt(Base64.getDecoder().decode(value.toString())), StandardCharsets.UTF_8);
                    if (value != null && "json".equalsIgnoreCase(type)) {
                        String json = value.toString();
                        if (json.startsWith("[")) value = new JsonArray(json);
                        else if (json.startsWith("{")) value = new JsonObject(json);
                        else throw new IllegalArgumentException("Invalid JSON in column " + name);
                    }
                    row.put(name, value);
                }
                rows.add(row);
            }
            mJsonResultSet = rows; return rows;
        } catch (Exception error) { throw new IllegalStateException("Cannot materialize query result", error); }
    }
    /**
     * Reads rows with decryption and requested column casing.
     *
     * @param columns columns for this operation
     * @param cipher cipher for this operation
     * @param letterCase letter case for this operation
     * @return decoded JSON array
     */
    public List<JsonObject> toJsonArray(List<String> columns, Cipher cipher, LetterCaseType letterCase) {
        return toJsonArray(null, columns, cipher, letterCase);
    }
    /**
     * Reads rows with decryption and original column names.
     *
     * @param columns columns for this operation
     * @param cipher cipher for this operation
     * @return decoded JSON array
     */
    public List<JsonObject> toJsonArray(List<String> columns, Cipher cipher) { return toJsonArray(null, columns, cipher, null); }
    /**
     * {@return cached rows, or the result of materializing the remaining cursor rows with default conversions}
     */
    public List<JsonObject> toJsonArray() { return toJsonArray(null, null, null, null); }
    /**
     * Reads rows with requested column casing.
     *
     * @param letterCase letter case for this operation
     * @return decoded JSON array
     */
    public List<JsonObject> toJsonArray(LetterCaseType letterCase) { return toJsonArray(null, null, null, letterCase); }
    /**
     * Reads rows with type overrides and requested column casing.
     *
     * @param types types for this operation
     * @param letterCase letter case for this operation
     * @return decoded JSON array
     */
    public List<JsonObject> toJsonArray(JsonObject types, LetterCaseType letterCase) { return toJsonArray(types, null, null, letterCase); }
    /**
     * Reads rows with type overrides and original column names.
     *
     * @param types types for this operation
     * @return decoded JSON array
     */
    public List<JsonObject> toJsonArray(JsonObject types) { return toJsonArray(types, null, null, null); }
    /**
     * Returns the live cursor's checkout handle, or null for a detached result.
     *
     * @return the connection
     */
    public Connection getConnection() {
        try { return resultSet == null || resultSet.getStatement() == null ? null : resultSet.getStatement().getConnection(); }
        catch (SQLException error) { throw new IllegalStateException("Cannot access cursor connection", error); }
    }
    /** Registers the provider-owned lease return performed when this cursor closes. */
    void onClose(Runnable action) { closeAction = action; }
    /**
     * Closes the live cursor and statement and returns the provider-managed checkout.
     * Calling close again after a successful close has no resource to release.
     * @throws SQLException if a cursor or statement cannot be closed
     */
    @Override public void close() throws SQLException {
        ResultSet rows = resultSet; resultSet = null; Runnable action = closeAction; closeAction = null;
        SQLException failure = null;
        if (rows != null) {
            Statement statement = null;
            try { statement = rows.getStatement(); } catch (SQLException error) { failure = error; }
            try { rows.close(); } catch (SQLException error) { if (failure == null) failure = error; else failure.addSuppressed(error); }
            if (statement != null) try { statement.close(); }
            catch (SQLException error) { if (failure == null) failure = error; else failure.addSuppressed(error); }
        }
        if (action != null) action.run();
        if (failure != null) throw failure;
    }
    /** {@return the retained cursor if present, or null for a detached or closed result} */
    public ResultSet getResultSet() { return resultSet; }
    /**
     * Sets a live cursor; callers supplying it own its lifetime.
     *
     * @param rows new result set
     */
    public void setResultSet(ResultSet rows) { resultSet = rows; }
    /**
     * Returns the recorded fetch-size hint.
     *
     * @return the fetch size
     */
    public int getFetchSize() { return fetchSize; }
    /**
     * Sets the recorded fetch-size hint.
     *
     * @param value new fetch size
     */
    public void setFetchSize(int value) { fetchSize = value; }
    /**
     * Returns copied column descriptions, available after JDBC resources close.
     *
     * @return the fields
     */
    public Column[] getFields() { return fields; }
    /**
     * Replaces the column descriptions.
     *
     * @param value new fields
     */
    public void setFields(Column[] value) { fields = value; }
    /**
     * Returns optional operation status associated with this result.
     *
     * @return the SQL operation result
     */
    public SQLOperationResult getSqlOperationResult() { return sqlOperationResult; }
    /**
     * Associates operation status with this result.
     *
     * @param value new SQL operation result
     */
    public void setSqlOperationResult(SQLOperationResult value) { sqlOperationResult = value; }
    /**
     * Returns the recorded execution time in milliseconds. For provider queries this includes
     * statement creation/preparation, parameter binding and executeQuery. It excludes executor
     * queueing, connection acquisition/validation, column metadata, row materialization and cleanup.
     * It measures a JDBC interval, not database CPU time.
     *
     * @return the duration
     */
    public long getDuration() { return duration; }
    /**
     * Sets elapsed execution time in milliseconds.
     *
     * @param value new duration
     */
    public void setDuration(long value) { duration = value; }
}
