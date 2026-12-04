package com.approok.provider.core.sql;

import java.sql.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Consumer;
import com.approok.core.json.JsonObject;
import com.approok.provider.core.sql.types.LetterCaseType;
import com.approok.security.Cipher;

/** Shared execution on an already owned connection; never commits, acquires or releases it. */
final class SQLExecution {
    /** Prevents construction of this internal helper. */
    private SQLExecution() { }
    /** Materializes all rows and closes both result set and statement before returning. */
    static QueryResult query(Connection connection, String sql, QueryParameter parameters, JsonObject types,
            List<String> encrypted, Cipher cipher, LetterCaseType letterCase, Consumer<Statement> observer) throws Exception {
        long started = System.nanoTime();
        try (Statement statement = parameters == null ? connection.createStatement() : connection.prepareStatement(sql)) {
            observer.accept(statement);
            ResultSet rows;
            if (parameters == null) rows = statement.executeQuery(sql);
            else { bind((PreparedStatement) statement, parameters, cipher, 0); rows = ((PreparedStatement) statement).executeQuery(); }
            try (rows) {
                QueryResult result = QueryResult.create(rows, elapsed(started));
                result.toJsonArray(types, encrypted, cipher, letterCase); result.setResultSet(null); return result;
            }
        } finally { observer.accept(null); }
    }
    /** Executes a single update even with null parameters, optionally copying generated keys. */
    static SQLUpdateResult update(Connection connection, String sql, QueryParameter parameters, Cipher cipher,
            boolean generatedKeys, Consumer<Statement> observer) throws Exception {
        long started = System.nanoTime();
        try (PreparedStatement statement = generatedKeys ? connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)
                : connection.prepareStatement(sql)) {
            observer.accept(statement); bind(statement, parameters, cipher, 0);
            long count = statement.executeLargeUpdate();
            List<JsonObject> keys = List.of();
            if (generatedKeys) try (ResultSet rows = statement.getGeneratedKeys()) {
                keys = QueryResult.create(rows).toJsonArray();
            }
            return new SQLUpdateResult(count, elapsed(started), keys);
        } finally { observer.accept(null); }
    }
    /** Executes chunks without transaction boundaries and preserves each JDBC update count. */
    static SQLBatchResult batch(Connection connection, String sql, List<QueryParameter> values, int batchSize,
            Cipher cipher, Consumer<Statement> observer) throws Exception {
        int size = chunkSize(batchSize, values.size());
        List<Long> counts = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            observer.accept(statement);
            for (int offset = 0; offset < values.size(); offset += size) {
                for (int i = offset; i < Math.min(values.size(), offset + size); i++) {
                    bind(statement, values.get(i), cipher, i); statement.addBatch();
                }
                long[] chunk = statement.executeLargeBatch();
                for (long count : chunk) {
                    if (count == Statement.EXECUTE_FAILED) throw new BatchUpdateException("Driver reported failed batch entry", null, 0, chunk, null);
                    counts.add(count);
                }
                statement.clearBatch();
            }
        } finally { observer.accept(null); }
        return new SQLBatchResult(counts.stream().mapToLong(Long::longValue).toArray());
    }
    /** Validates batch size; -1 means all rows in one execution and empty input is valid. */
    static int chunkSize(int requested, int rows) {
        if (requested == 0 || requested < -1) throw new IllegalArgumentException("Batch size must be positive or -1");
        return requested == -1 ? Math.max(1, rows) : requested;
    }
    /** Binds typed, untyped, encrypted and generated sequence values using the same rules. */
    static void bind(PreparedStatement statement, QueryParameter parameters, Cipher cipher, long rowOffset) throws Exception {
        statement.clearParameters();
        if (parameters == null) return;
        int index = 1;
        for (QueryParameterValue parameter : parameters.getValues()) {
            if (parameter.isAutoIncrement()) statement.setLong(index, parameter.getAutoIncrementStart() + rowOffset);
            else {
                Object value = parameter.getValue();
                if (value instanceof OwnedSQLArray owned) value = owned.driverArray();
                if (parameter.isEncrypt() && cipher != null) value = new String(Base64.getEncoder()
                        .encode(cipher.encryptWithPublicKey((byte[]) value)), StandardCharsets.UTF_8);
                if (value instanceof java.sql.Array array) statement.setArray(index, array);
                else if (parameter.isPlainText() || parameter.getSqlType() == null) statement.setObject(index, value);
                else statement.setObject(index, value, parameter.getSqlType().getVendorTypeNumber());
            }
            index++;
        }
    }
    /** Builds the existing insert syntax, retaining explicit PostgreSQL type casts. */
    static String insert(String table, QueryParameter columns) {
        StringJoiner names = new StringJoiner(","); StringJoiner placeholders = new StringJoiner(",");
        for (QueryParameterValue column : columns.getValues()) {
            String[] parts = column.getValue().toString().split("::", 2);
            names.add(parts[0]); placeholders.add(parts.length == 2 ? "?::" + parts[1] : "?");
        }
        return "INSERT INTO " + table + " (" + names + ") VALUES (" + placeholders + ")";
    }
    /** Converts a monotonic start time to elapsed milliseconds. */
    static long elapsed(long start) { return (System.nanoTime() - start) / 1_000_000; }
}
