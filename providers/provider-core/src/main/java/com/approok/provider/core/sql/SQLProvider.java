package com.approok.provider.core.sql;

import java.sql.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.async.Promise;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.provider.core.BatchOperationException;
import com.approok.provider.core.ConnectionPool;
import com.approok.provider.core.DataSourceProvider;
import com.approok.provider.core.sql.types.ExecutionStatus;
import com.approok.provider.core.sql.types.LetterCaseType;
import com.approok.security.Cipher;

/**
 * Executes JDBC operations with an application-supplied pool and a JDBC executor.
 * Standalone materialized results release resources before normal delivery. Use
 * {@link #executeQueryCursor} when the caller needs a live cursor, and close that result
 * when finished. Use {@link #withTransaction} for dependent steps on a single lease.
 * Extend the provider for a new JDBC dialect and supply its pagination SQL through
 * {@link #generateLimittedQuery(String, long)} and {@link #generateSeekQuery(String, long, long)}.
 */
public abstract class SQLProvider implements DataSourceProvider {
    private Context context;
    private ConnectionPool<Connection> connectionPool;
    private Cipher cipher;
    private LetterCaseType defaultColumnLetterCase = LetterCaseType.ORIGINAL;
    private DateTimeFormatter dateTimeFormatter = DateTimeFormatter.ofPattern("YYYY-MM-dd HH:mm:ss");
    private Executor jdbcExecutor = SQLExecutors.JDBC;
    private TransactionOptions transactionOptions = new TransactionOptions();
    /** Creates an unconfigured provider; attach its pool and optional Context before use. */
	public SQLProvider() {

	}

    /**
     * Executes a query and transfers an open cursor and connection lease to the callback.
     * Close the result after reading, for example with try-with-resources in the callback.
     * @param query SQL select statement
     * @param parameter positional arguments, or null for an ordinary statement
     * @param handler receives the cursor result or acquisition or execution failure
     */
    public void executeQueryCursor(String query, QueryParameter parameter, Handler<AsyncResult<QueryResult>> handler) {
        SQLConnectionPool pool;
        try { pool = sqlPool(); } catch (Throwable error) { SQLExecutors.deliver(handler, Future.failedFuture(error)); return; }
        pool.acquireAsync(true, jdbcExecutor, transactionOptions.getAcquireTimeoutMillis(), pool.getRetriesCount(), acquired -> {
            if (acquired.failed()) { SQLExecutors.deliver(handler, Future.failedFuture(acquired.cause())); return; }
            Connection connection = acquired.result(); QueryResult cursor;
            try {
                long started = System.nanoTime();
                Statement statement = parameter == null ? connection.createStatement() : connection.prepareStatement(query);
                ResultSet rows;
                if (parameter == null) rows = statement.executeQuery(query);
                else { SQLExecution.bind((PreparedStatement) statement, parameter, cipher, 0); rows = ((PreparedStatement) statement).executeQuery(); }
                cursor = QueryResult.create(rows, SQLExecution.elapsed(started));
                cursor.onClose(() -> pool.releaseConnection(connection));
            } catch (Throwable error) {
                pool.releaseConnection(connection); SQLExecutors.deliver(handler, Future.failedFuture(error)); return;
            }
            try { handler.handle(Future.succeededFuture(cursor)); }
            catch (Throwable error) { try { cursor.close(); } catch (Throwable cleanup) { error.addSuppressed(cleanup); } SQLExecutors.report(error); }
        });
    }

    /**
     * Executes a standalone query with bound parameters and returns detached rows.
     * fieldTypes overrides column type conversion.
     * Decrypts selected encrypted columns using cipher.
     * Applies the requested column-name casing.
     *
     * @param query the SQL statement to execute or wrap
     * @param fieldTypes column conversion overrides, or {@code null} to use the driver types
     * @param encryptedColumns column names to decrypt, or {@code null} to omit decryption
     * @param cipher the cipher for decrypting the selected columns
     * @param parameter the values to bind in placeholder order, or {@code null} for no bindings
     * @param columnLetterCaseType column label casing, or {@code null} to use the provider default
     * @param handler callback that receives the query result or a reported failure
     */
    public void executeQuery(String query, JsonObject fieldTypes, List<String> encryptedColumns, Cipher cipher,
			QueryParameter parameter, LetterCaseType columnLetterCaseType, Handler<AsyncResult<QueryResult>> handler) {
        standalone(true, query, connection -> SQLExecution.query(connection, query, parameter, fieldTypes,
                encryptedColumns, cipher, columnLetterCaseType == null ? defaultColumnLetterCase : columnLetterCaseType,
                ignored -> { }), handler);
    }

    /**
     * Executes a standalone query and returns detached rows.
     *
     * @param query the SQL statement to execute or wrap
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(query, null, null, null, null, null, handler);
	}

    /**
     * Executes a standalone query and returns detached rows.
     * fieldTypes overrides column type conversion.
     *
     * @param query the SQL statement to execute or wrap
     * @param fieldTypes column conversion overrides, or {@code null} to use the driver types
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, JsonObject fieldTypes, Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(query, fieldTypes, null, null, null, null, handler);
	}

    /**
     * Executes a standalone query with bound parameters and returns detached rows.
     * @param query SQL select statement with positional placeholders
     * @param parameter positional bindings in query order
     * @param handler receives detached rows or failure
     */
	public void executeQuery(String query, QueryParameter parameter, Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(query, null, null, null, parameter, null, handler);
	}

    /**
     * Executes a standalone query with bound parameters and returns detached rows.
     * fieldTypes overrides column type conversion.
     *
     * @param query the SQL statement to execute or wrap
     * @param fieldTypes column conversion overrides, or {@code null} to use the driver types
     * @param parameter the values to bind in placeholder order, or {@code null} for no bindings
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, JsonObject fieldTypes, QueryParameter parameter,
			Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(query, fieldTypes, null, null, parameter, null, handler);
	}

    /**
     * Executes a standalone query and returns detached rows.
     * Applies the requested column-name casing.
     *
     * @param query the SQL statement to execute or wrap
     * @param columnLetterCaseType column label casing, or {@code null} to use the provider default
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, LetterCaseType columnLetterCaseType,
			Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(query, null, null, null, null, columnLetterCaseType, handler);
	}

    /**
     * Executes a standalone query and returns detached rows.
     * fieldTypes overrides column type conversion.
     * Applies the requested column-name casing.
     *
     * @param query the SQL statement to execute or wrap
     * @param fieldTypes column conversion overrides, or {@code null} to use the driver types
     * @param columnLetterCaseType column label casing, or {@code null} to use the provider default
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, JsonObject fieldTypes, LetterCaseType columnLetterCaseType,
			Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(query, fieldTypes, null, null, null, columnLetterCaseType, handler);
	}

    /**
     * Executes a standalone query with bound parameters and returns detached rows.
     * Applies the requested column-name casing.
     *
     * @param query the SQL statement to execute or wrap
     * @param parameter the values to bind in placeholder order, or {@code null} for no bindings
     * @param columnLetterCaseType column label casing, or {@code null} to use the provider default
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, QueryParameter parameter, LetterCaseType columnLetterCaseType,
			Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(query, null, null, null, parameter, columnLetterCaseType, handler);
	}

    /**
     * Executes a standalone query with bound parameters and returns detached rows.
     * fieldTypes overrides column type conversion.
     * Applies the requested column-name casing.
     *
     * @param query the SQL statement to execute or wrap
     * @param fieldTypes column conversion overrides, or {@code null} to use the driver types
     * @param parameter the values to bind in placeholder order, or {@code null} for no bindings
     * @param columnLetterCaseType column label casing, or {@code null} to use the provider default
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, JsonObject fieldTypes, QueryParameter parameter,
			LetterCaseType columnLetterCaseType, Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(query, fieldTypes, null, null, parameter, columnLetterCaseType, handler);
	}

    /**
     * Executes a standalone query and returns detached rows.
     * Decrypts selected encrypted columns using cipher.
     *
     * @param query the SQL statement to execute or wrap
     * @param encryptedColumns column names to decrypt, or {@code null} to omit decryption
     * @param cipher the cipher for decrypting the selected columns
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, List<String> encryptedColumns, Cipher cipher,
			Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(query, null, encryptedColumns, cipher, null, null, handler);
	}

    /**
     * Executes a standalone query and returns detached rows.
     * fieldTypes overrides column type conversion.
     * Decrypts selected encrypted columns using cipher.
     *
     * @param query the SQL statement to execute or wrap
     * @param fieldTypes column conversion overrides, or {@code null} to use the driver types
     * @param encryptedColumns column names to decrypt, or {@code null} to omit decryption
     * @param cipher the cipher for decrypting the selected columns
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, JsonObject fieldTypes, List<String> encryptedColumns, Cipher cipher,
			Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(query, fieldTypes, encryptedColumns, cipher, null, null, handler);
	}

    /**
     * Executes a standalone query with bound parameters and returns detached rows.
     * Decrypts selected encrypted columns using cipher.
     *
     * @param query the SQL statement to execute or wrap
     * @param parameter the values to bind in placeholder order, or {@code null} for no bindings
     * @param encryptedColumns column names to decrypt, or {@code null} to omit decryption
     * @param cipher the cipher for decrypting the selected columns
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, QueryParameter parameter, List<String> encryptedColumns, Cipher cipher,
			Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(query, null, encryptedColumns, cipher, parameter, null, handler);
	}

    /**
     * Executes a standalone query with bound parameters and returns detached rows.
     * fieldTypes overrides column type conversion.
     * Decrypts selected encrypted columns using cipher.
     *
     * @param query the SQL statement to execute or wrap
     * @param fieldTypes column conversion overrides, or {@code null} to use the driver types
     * @param parameter the values to bind in placeholder order, or {@code null} for no bindings
     * @param encryptedColumns column names to decrypt, or {@code null} to omit decryption
     * @param cipher the cipher for decrypting the selected columns
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, JsonObject fieldTypes, QueryParameter parameter,
			List<String> encryptedColumns, Cipher cipher, Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(query, fieldTypes, encryptedColumns, cipher, parameter, null, handler);
	}

    /**
     * Executes a standalone query and returns detached rows.
     * Decrypts selected encrypted columns using cipher.
     * Applies the requested column-name casing.
     *
     * @param query the SQL statement to execute or wrap
     * @param columnLetterCaseType column label casing, or {@code null} to use the provider default
     * @param encryptedColumns column names to decrypt, or {@code null} to omit decryption
     * @param cipher the cipher for decrypting the selected columns
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, LetterCaseType columnLetterCaseType, List<String> encryptedColumns,
			Cipher cipher, Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(query, null, encryptedColumns, cipher, null, columnLetterCaseType, handler);
	}

    /**
     * Executes a standalone query and returns detached rows.
     * fieldTypes overrides column type conversion.
     * Decrypts selected encrypted columns using cipher.
     * Applies the requested column-name casing.
     *
     * @param query the SQL statement to execute or wrap
     * @param fieldTypes column conversion overrides, or {@code null} to use the driver types
     * @param columnLetterCaseType column label casing, or {@code null} to use the provider default
     * @param encryptedColumns column names to decrypt, or {@code null} to omit decryption
     * @param cipher the cipher for decrypting the selected columns
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, JsonObject fieldTypes, LetterCaseType columnLetterCaseType,
			List<String> encryptedColumns, Cipher cipher, Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(query, fieldTypes, encryptedColumns, cipher, null, columnLetterCaseType, handler);
	}

    /**
     * Executes a standalone query with bound parameters and returns detached rows.
     * Decrypts selected encrypted columns using cipher.
     * Applies the requested column-name casing.
     *
     * @param query the SQL statement to execute or wrap
     * @param parameter the values to bind in placeholder order, or {@code null} for no bindings
     * @param columnLetterCaseType column label casing, or {@code null} to use the provider default
     * @param encryptedColumns column names to decrypt, or {@code null} to omit decryption
     * @param cipher the cipher for decrypting the selected columns
     * @param handler callback that receives the query result or a reported failure
     */
    public void executeQuery(String query, QueryParameter parameter, LetterCaseType columnLetterCaseType,
			List<String> encryptedColumns, Cipher cipher, Handler<AsyncResult<QueryResult>> handler) {
        executeQuery(query, null, encryptedColumns, cipher, parameter, columnLetterCaseType, handler);
    }

    /**
     * Executes a standalone query and returns detached rows.
     * Applies this adapter's row limit before execution.
     *
     * @param query the SQL statement to execute or wrap
     * @param fetchSize the maximum rows to include in the requested page
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, long fetchSize, Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(generateLimittedQuery(query, fetchSize), null, null, null, null, null, handler);
	}

    /**
     * Executes a standalone query and returns detached rows.
     * Applies this adapter's offset and limit before execution.
     *
     * @param query the SQL statement to execute or wrap
     * @param offset offset at which to start
     * @param fetchSize the maximum rows to include in the requested page
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, long offset, long fetchSize, Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(generateSeekQuery(query, offset, fetchSize), null, null, null, null, null, handler);
	}

    /**
     * Executes a standalone query and returns detached rows.
     * Applies this adapter's row limit before execution.
     * fieldTypes overrides column type conversion.
     *
     * @param query the SQL statement to execute or wrap
     * @param fetchSize the maximum rows to include in the requested page
     * @param fieldTypes column conversion overrides, or {@code null} to use the driver types
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, long fetchSize, JsonObject fieldTypes,
			Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(generateLimittedQuery(query, fetchSize), fieldTypes, null, null, null, null, handler);
	}

    /**
     * Executes a standalone query and returns detached rows.
     * Applies this adapter's offset and limit before execution.
     * fieldTypes overrides column type conversion.
     *
     * @param query the SQL statement to execute or wrap
     * @param offset offset at which to start
     * @param fetchSize the maximum rows to include in the requested page
     * @param fieldTypes column conversion overrides, or {@code null} to use the driver types
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, long offset, long fetchSize, JsonObject fieldTypes,
			Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(generateSeekQuery(query, offset, fetchSize), fieldTypes, null, null, null, null, handler);
	}

    /**
     * Executes a standalone query with bound parameters and returns detached rows.
     * Applies this adapter's row limit before execution.
     *
     * @param query the SQL statement to execute or wrap
     * @param fetchSize the maximum rows to include in the requested page
     * @param parameter the values to bind in placeholder order, or {@code null} for no bindings
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, long fetchSize, QueryParameter parameter,
			Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(generateLimittedQuery(query, fetchSize), null, null, null, parameter, null, handler);
	}

    /**
     * Executes a standalone query with bound parameters and returns detached rows.
     * Applies this adapter's offset and limit before execution.
     *
     * @param query the SQL statement to execute or wrap
     * @param offset offset at which to start
     * @param fetchSize the maximum rows to include in the requested page
     * @param parameter the values to bind in placeholder order, or {@code null} for no bindings
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, long offset, long fetchSize, QueryParameter parameter,
			Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(generateSeekQuery(query, offset, fetchSize), null, null, null, parameter, null, handler);
	}

    /**
     * Executes a standalone query with bound parameters and returns detached rows.
     * Applies this adapter's row limit before execution.
     * fieldTypes overrides column type conversion.
     *
     * @param query the SQL statement to execute or wrap
     * @param fetchSize the maximum rows to include in the requested page
     * @param fieldTypes column conversion overrides, or {@code null} to use the driver types
     * @param parameter the values to bind in placeholder order, or {@code null} for no bindings
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, long fetchSize, JsonObject fieldTypes, QueryParameter parameter,
			Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(generateLimittedQuery(query, fetchSize), fieldTypes, null, null, parameter, null, handler);
	}

    /**
     * Executes a standalone query with bound parameters and returns detached rows.
     * Applies this adapter's offset and limit before execution.
     * fieldTypes overrides column type conversion.
     *
     * @param query the SQL statement to execute or wrap
     * @param offset offset at which to start
     * @param fetchSize the maximum rows to include in the requested page
     * @param fieldTypes column conversion overrides, or {@code null} to use the driver types
     * @param parameter the values to bind in placeholder order, or {@code null} for no bindings
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, long offset, long fetchSize, JsonObject fieldTypes, QueryParameter parameter,
			Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(generateSeekQuery(query, offset, fetchSize), fieldTypes, null, null, parameter, null, handler);
	}

    /**
     * Executes a standalone query and returns detached rows.
     * Applies this adapter's row limit before execution.
     * Applies the requested column-name casing.
     *
     * @param query the SQL statement to execute or wrap
     * @param fetchSize the maximum rows to include in the requested page
     * @param columnLetterCaseType column label casing, or {@code null} to use the provider default
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, long fetchSize, LetterCaseType columnLetterCaseType,
			Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(generateLimittedQuery(query, fetchSize), null, null, null, null, columnLetterCaseType, handler);
	}

    /**
     * Executes a standalone query and returns detached rows.
     * Applies this adapter's offset and limit before execution.
     * Applies the requested column-name casing.
     *
     * @param query the SQL statement to execute or wrap
     * @param offset offset at which to start
     * @param fetchSize the maximum rows to include in the requested page
     * @param columnLetterCaseType column label casing, or {@code null} to use the provider default
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, long offset, long fetchSize, LetterCaseType columnLetterCaseType,
			Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(generateSeekQuery(query, offset, fetchSize), null, null, null, null, columnLetterCaseType,
				handler);
	}

    /**
     * Executes a standalone query and returns detached rows.
     * Applies this adapter's row limit before execution.
     * fieldTypes overrides column type conversion.
     * Applies the requested column-name casing.
     *
     * @param query the SQL statement to execute or wrap
     * @param fetchSize the maximum rows to include in the requested page
     * @param fieldTypes column conversion overrides, or {@code null} to use the driver types
     * @param columnLetterCaseType column label casing, or {@code null} to use the provider default
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, long fetchSize, JsonObject fieldTypes, LetterCaseType columnLetterCaseType,
			Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(generateLimittedQuery(query, fetchSize), fieldTypes, null, null, null, columnLetterCaseType,
				handler);
	}

    /**
     * Executes a standalone query and returns detached rows.
     * Applies this adapter's offset and limit before execution.
     * fieldTypes overrides column type conversion.
     * Applies the requested column-name casing.
     *
     * @param query the SQL statement to execute or wrap
     * @param offset offset at which to start
     * @param fetchSize the maximum rows to include in the requested page
     * @param fieldTypes column conversion overrides, or {@code null} to use the driver types
     * @param columnLetterCaseType column label casing, or {@code null} to use the provider default
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, long offset, long fetchSize, JsonObject fieldTypes,
			LetterCaseType columnLetterCaseType, Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(generateSeekQuery(query, offset, fetchSize), fieldTypes, null, null, null, columnLetterCaseType,
				handler);
	}

    /**
     * Executes a standalone query with bound parameters and returns detached rows.
     * Applies this adapter's row limit before execution.
     * Applies the requested column-name casing.
     *
     * @param query the SQL statement to execute or wrap
     * @param fetchSize the maximum rows to include in the requested page
     * @param parameter the values to bind in placeholder order, or {@code null} for no bindings
     * @param columnLetterCaseType column label casing, or {@code null} to use the provider default
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, long fetchSize, QueryParameter parameter,
			LetterCaseType columnLetterCaseType, Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(generateLimittedQuery(query, fetchSize), null, null, null, parameter, columnLetterCaseType,
				handler);
	}

    /**
     * Executes a standalone query with bound parameters and returns detached rows.
     * Applies this adapter's offset and limit before execution.
     * Applies the requested column-name casing.
     *
     * @param query the SQL statement to execute or wrap
     * @param offset offset at which to start
     * @param fetchSize the maximum rows to include in the requested page
     * @param parameter the values to bind in placeholder order, or {@code null} for no bindings
     * @param columnLetterCaseType column label casing, or {@code null} to use the provider default
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, long offset, long fetchSize, QueryParameter parameter,
			LetterCaseType columnLetterCaseType, Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(generateSeekQuery(query, offset, fetchSize), null, null, null, parameter, columnLetterCaseType,
				handler);
	}

    /**
     * Executes a standalone query with bound parameters and returns detached rows.
     * Applies this adapter's row limit before execution.
     * fieldTypes overrides column type conversion.
     * Applies the requested column-name casing.
     *
     * @param query the SQL statement to execute or wrap
     * @param fetchSize the maximum rows to include in the requested page
     * @param fieldTypes column conversion overrides, or {@code null} to use the driver types
     * @param parameter the values to bind in placeholder order, or {@code null} for no bindings
     * @param columnLetterCaseType column label casing, or {@code null} to use the provider default
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, long fetchSize, JsonObject fieldTypes, QueryParameter parameter,
			LetterCaseType columnLetterCaseType, Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(generateLimittedQuery(query, fetchSize), fieldTypes, null, null, parameter, columnLetterCaseType,
				handler);
	}

    /**
     * Executes a standalone query with bound parameters and returns detached rows.
     * Applies this adapter's offset and limit before execution.
     * fieldTypes overrides column type conversion.
     * Applies the requested column-name casing.
     *
     * @param query the SQL statement to execute or wrap
     * @param offset offset at which to start
     * @param fetchSize the maximum rows to include in the requested page
     * @param fieldTypes column conversion overrides, or {@code null} to use the driver types
     * @param parameter the values to bind in placeholder order, or {@code null} for no bindings
     * @param columnLetterCaseType column label casing, or {@code null} to use the provider default
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, long offset, long fetchSize, JsonObject fieldTypes, QueryParameter parameter,
			LetterCaseType columnLetterCaseType, Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(generateSeekQuery(query, offset, fetchSize), fieldTypes, null, null, parameter,
				columnLetterCaseType, handler);
	}

    /**
     * Executes a standalone query and returns detached rows.
     * Applies this adapter's row limit before execution.
     * Decrypts selected encrypted columns using cipher.
     * Applies the requested column-name casing.
     *
     * @param query the SQL statement to execute or wrap
     * @param fetchSize the maximum rows to include in the requested page
     * @param columnLetterCaseType column label casing, or {@code null} to use the provider default
     * @param encryptedColumns column names to decrypt, or {@code null} to omit decryption
     * @param cipher the cipher for decrypting the selected columns
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, long fetchSize, LetterCaseType columnLetterCaseType,
			List<String> encryptedColumns, Cipher cipher, Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(generateLimittedQuery(query, fetchSize), null, encryptedColumns, cipher, null,
				columnLetterCaseType, handler);
	}

    /**
     * Executes a standalone query and returns detached rows.
     * Applies this adapter's offset and limit before execution.
     * Decrypts selected encrypted columns using cipher.
     * Applies the requested column-name casing.
     *
     * @param query the SQL statement to execute or wrap
     * @param offset offset at which to start
     * @param fetchSize the maximum rows to include in the requested page
     * @param columnLetterCaseType column label casing, or {@code null} to use the provider default
     * @param encryptedColumns column names to decrypt, or {@code null} to omit decryption
     * @param cipher the cipher for decrypting the selected columns
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, long offset, long fetchSize, LetterCaseType columnLetterCaseType,
			List<String> encryptedColumns, Cipher cipher, Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(generateSeekQuery(query, offset, fetchSize), null, encryptedColumns, cipher, null,
				columnLetterCaseType, handler);
	}

    /**
     * Executes a standalone query and returns detached rows.
     * Applies this adapter's row limit before execution.
     * fieldTypes overrides column type conversion.
     * Decrypts selected encrypted columns using cipher.
     * Applies the requested column-name casing.
     *
     * @param query the SQL statement to execute or wrap
     * @param fetchSize the maximum rows to include in the requested page
     * @param fieldTypes column conversion overrides, or {@code null} to use the driver types
     * @param columnLetterCaseType column label casing, or {@code null} to use the provider default
     * @param encryptedColumns column names to decrypt, or {@code null} to omit decryption
     * @param cipher the cipher for decrypting the selected columns
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, long fetchSize, JsonObject fieldTypes, LetterCaseType columnLetterCaseType,
			List<String> encryptedColumns, Cipher cipher, Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(generateLimittedQuery(query, fetchSize), fieldTypes, encryptedColumns, cipher, null,
				columnLetterCaseType, handler);
	}

    /**
     * Executes a standalone query and returns detached rows.
     * Applies this adapter's offset and limit before execution.
     * fieldTypes overrides column type conversion.
     * Decrypts selected encrypted columns using cipher.
     * Applies the requested column-name casing.
     *
     * @param query the SQL statement to execute or wrap
     * @param offset offset at which to start
     * @param fetchSize the maximum rows to include in the requested page
     * @param fieldTypes column conversion overrides, or {@code null} to use the driver types
     * @param columnLetterCaseType column label casing, or {@code null} to use the provider default
     * @param encryptedColumns column names to decrypt, or {@code null} to omit decryption
     * @param cipher the cipher for decrypting the selected columns
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, long offset, long fetchSize, JsonObject fieldTypes,
			LetterCaseType columnLetterCaseType, List<String> encryptedColumns, Cipher cipher,
			Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(generateSeekQuery(query, offset, fetchSize), fieldTypes, encryptedColumns, cipher, null,
				columnLetterCaseType, handler);
	}

    /**
     * Executes a standalone query with bound parameters and returns detached rows.
     * Applies this adapter's row limit before execution.
     * Decrypts selected encrypted columns using cipher.
     * Applies the requested column-name casing.
     *
     * @param query the SQL statement to execute or wrap
     * @param fetchSize the maximum rows to include in the requested page
     * @param parameter the values to bind in placeholder order, or {@code null} for no bindings
     * @param columnLetterCaseType column label casing, or {@code null} to use the provider default
     * @param encryptedColumns column names to decrypt, or {@code null} to omit decryption
     * @param cipher the cipher for decrypting the selected columns
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, long fetchSize, QueryParameter parameter,
			LetterCaseType columnLetterCaseType, List<String> encryptedColumns, Cipher cipher,
			Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(generateLimittedQuery(query, fetchSize), null, encryptedColumns, cipher, parameter,
				columnLetterCaseType, handler);
	}

    /**
     * Executes a standalone query with bound parameters and returns detached rows.
     * Applies this adapter's offset and limit before execution.
     * Decrypts selected encrypted columns using cipher.
     * Applies the requested column-name casing.
     *
     * @param query the SQL statement to execute or wrap
     * @param offset offset at which to start
     * @param fetchSize the maximum rows to include in the requested page
     * @param parameter the values to bind in placeholder order, or {@code null} for no bindings
     * @param columnLetterCaseType column label casing, or {@code null} to use the provider default
     * @param encryptedColumns column names to decrypt, or {@code null} to omit decryption
     * @param cipher the cipher for decrypting the selected columns
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, long offset, long fetchSize, QueryParameter parameter,
			LetterCaseType columnLetterCaseType, List<String> encryptedColumns, Cipher cipher,
			Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(generateSeekQuery(query, offset, fetchSize), null, encryptedColumns, cipher, parameter,
				columnLetterCaseType, handler);
	}

    /**
     * Executes a standalone query with bound parameters and returns detached rows.
     * Applies this adapter's row limit before execution.
     * fieldTypes overrides column type conversion.
     * Decrypts selected encrypted columns using cipher.
     * Applies the requested column-name casing.
     *
     * @param query the SQL statement to execute or wrap
     * @param fetchSize the maximum rows to include in the requested page
     * @param fieldTypes column conversion overrides, or {@code null} to use the driver types
     * @param parameter the values to bind in placeholder order, or {@code null} for no bindings
     * @param columnLetterCaseType column label casing, or {@code null} to use the provider default
     * @param encryptedColumns column names to decrypt, or {@code null} to omit decryption
     * @param cipher the cipher for decrypting the selected columns
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, long fetchSize, JsonObject fieldTypes, QueryParameter parameter,
			LetterCaseType columnLetterCaseType, List<String> encryptedColumns, Cipher cipher,
			Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(generateLimittedQuery(query, fetchSize), fieldTypes, encryptedColumns, cipher, parameter,
				columnLetterCaseType, handler);
	}

    /**
     * Executes a standalone query with bound parameters and returns detached rows.
     * Applies this adapter's offset and limit before execution.
     * fieldTypes overrides column type conversion.
     * Decrypts selected encrypted columns using cipher.
     * Applies the requested column-name casing.
     *
     * @param query the SQL statement to execute or wrap
     * @param offset offset at which to start
     * @param fetchSize the maximum rows to include in the requested page
     * @param fieldTypes column conversion overrides, or {@code null} to use the driver types
     * @param parameter the values to bind in placeholder order, or {@code null} for no bindings
     * @param columnLetterCaseType column label casing, or {@code null} to use the provider default
     * @param encryptedColumns column names to decrypt, or {@code null} to omit decryption
     * @param cipher the cipher for decrypting the selected columns
     * @param handler callback that receives the query result or a reported failure
     */
	public void executeQuery(String query, long offset, long fetchSize, JsonObject fieldTypes, QueryParameter parameter,
			LetterCaseType columnLetterCaseType, List<String> encryptedColumns, Cipher cipher,
			Handler<AsyncResult<QueryResult>> handler) {
		executeQuery(generateSeekQuery(query, offset, fetchSize), fieldTypes, encryptedColumns, cipher, parameter,
				columnLetterCaseType, handler);
	}

    /**
     * Inserts one standalone row with typed/encrypted parameters and returns after resource cleanup.
     *
     * @param tableName table name
     * @param columns columns for this operation
     * @param values values for this operation
     * @param handler callback that receives the SQL operation result result or a reported failure
     */
    public void insertRow(String tableName, QueryParameter columns, QueryParameter values,
			Handler<AsyncResult<SQLOperationResult>> handler) {
        try { executeStatement(SQLExecution.insert(tableName, columns), values, handler); }
        catch (Throwable error) { SQLExecutors.deliver(handler, Future.failedFuture(error)); }
    }

    /**
     * Inserts standalone batch chunks. Each positive-size chunk commits independently; -1 commits the whole list once. A failed chunk is rolled back; continueOnError records failure before continuing.
     *
     * @param tableName table name
     * @param columns columns for this operation
     * @param values values for this operation
     * @param batchSize number of entries per batch
     * @param batchCallbackAddress batch callback address for this operation
     * @param continueOnError whether continue on error is enabled
     * @param handler callback that receives the result or a reported failure
     */
    public void insertRows(String tableName, QueryParameter columns, List<QueryParameter> values, int batchSize,
			String batchCallbackAddress, boolean continueOnError,
			Handler<AsyncResult<List<SQLOperationResult>>> handler) {
        try { executeBatchStatement(SQLExecution.insert(tableName, columns), values, batchSize, batchCallbackAddress, continueOnError, handler); }
        catch (Throwable error) { SQLExecutors.deliver(handler, Future.failedFuture(error)); }
    }

    /**
     * Inserts standalone batch chunks. Each positive-size chunk commits independently; -1 commits the whole list once. A failed chunk is rolled back; continueOnError records failure before continuing.
     *
     * @param tableName table name
     * @param columns columns for this operation
     * @param values values for this operation
     * @param batchSize number of entries per batch
     * @param handler callback that receives the result or a reported failure
     */
	public void insertRows(String tableName, QueryParameter columns, List<QueryParameter> values, int batchSize,
			Handler<AsyncResult<List<SQLOperationResult>>> handler) {
		insertRows(tableName, columns, values, batchSize, null, false, handler);
	}

    /**
     * Inserts standalone batch chunks. Each positive-size chunk commits independently; -1 commits the whole list once. A failed chunk is rolled back; continueOnError records failure before continuing.
     *
     * @param tableName table name
     * @param columns columns for this operation
     * @param values values for this operation
     * @param batchSize number of entries per batch
     * @param continueOnError whether continue on error is enabled
     * @param handler callback that receives the result or a reported failure
     */
	public void insertRows(String tableName, QueryParameter columns, List<QueryParameter> values, int batchSize,
			boolean continueOnError, Handler<AsyncResult<List<SQLOperationResult>>> handler) {
		insertRows(tableName, columns, values, batchSize, null, continueOnError, handler);
	}

    /**
     * Executes standalone batch chunks with independent commits. -1 means one final commit, zero/other negatives are rejected, and failed chunks roll back before reuse. Failure summaries remain FAIL even when continueOnError returns a result list.
     *
     * @param statement statement for this operation
     * @param values values for this operation
     * @param batchSize number of entries per batch
     * @param batchCallbackAddress batch callback address for this operation
     * @param continueOnError whether continue on error is enabled
     * @param handler callback that receives the result or a reported failure
     */
    public void executeBatchStatement(String statement, List<QueryParameter> values, int batchSize,
			String batchCallbackAddress, boolean continueOnError,
			Handler<AsyncResult<List<SQLOperationResult>>> handler) {
        standalone(false, statement, connection -> legacyBatch(connection, statement, values, batchSize, batchCallbackAddress, continueOnError), handler);
    }

    /**
     * Executes standalone batch chunks with independent commits. -1 means one final commit, zero/other negatives are rejected, and failed chunks roll back before reuse. Failure summaries remain FAIL even when continueOnError returns a result list.
     *
     * @param statement statement for this operation
     * @param values values for this operation
     * @param batchSize number of entries per batch
     * @param continueOnError whether continue on error is enabled
     * @param handler callback that receives the result or a reported failure
     */
	public void executeBatchStatement(String statement, List<QueryParameter> values, int batchSize,
			boolean continueOnError, Handler<AsyncResult<List<SQLOperationResult>>> handler) {
		executeBatchStatement(statement, values, batchSize, null, continueOnError, handler);
	}

    /**
     * Executes standalone batch chunks with independent commits. -1 means one final commit, zero/other negatives are rejected, and failed chunks roll back before reuse. Failure summaries remain FAIL even when continueOnError returns a result list.
     *
     * @param statement statement for this operation
     * @param values values for this operation
     * @param batchSize number of entries per batch
     * @param handler callback that receives the result or a reported failure
     */
	public void executeBatchStatement(String statement, List<QueryParameter> values, int batchSize,
			Handler<AsyncResult<List<SQLOperationResult>>> handler) {
		executeBatchStatement(statement, values, batchSize, null, false, handler);
	}

    /**
     * Executes standalone batch chunks with independent commits. -1 means one final commit, zero/other negatives are rejected, and failed chunks roll back before reuse. Failure summaries remain FAIL even when continueOnError returns a result list.
     *
     * @param statement statement for this operation
     * @param values values for this operation
     * @param batchSize number of entries per batch
     * @param batchCallbackAddress batch callback address for this operation
     * @param handler callback that receives the result or a reported failure
     */
	public void executeBatchStatement(String statement, List<QueryParameter> values, int batchSize,
			String batchCallbackAddress, Handler<AsyncResult<List<SQLOperationResult>>> handler) {
		executeBatchStatement(statement, values, batchSize, batchCallbackAddress, false, handler);
	}

    /**
     * Executes one standalone statement, including when values is null; reports the actual JDBC update count.
     *
     * @param statement statement for this operation
     * @param values values for this operation
     * @param handler callback that receives the SQL operation result result or a reported failure
     */
    public void executeStatement(String statement, QueryParameter values,
			Handler<AsyncResult<SQLOperationResult>> handler) {
        standalone(true, statement, connection -> SQLExecution.update(connection, statement, values, cipher, false, ignored -> { }), handler);
    }

    /**
     * Builds this adapter's row-limited SQL; this method does not execute a query.
     *
     * @param query the SQL statement to execute or wrap
     * @param fetchSize the maximum rows to include in the requested page
     * @return the generate limitted query result
     */
	public abstract String generateLimittedQuery(String query, long fetchSize);

    /**
     * Builds this adapter's offset/limit SQL; this method does not execute a query.
     *
     * @param query the SQL statement to execute or wrap
     * @param offset offset at which to start
     * @param fetchSize the maximum rows to include in the requested page
     * @return the generate seek query result
     */
	public abstract String generateSeekQuery(String query, long offset, long fetchSize);

    /**
     * Reads database metadata sequentially on the JDBC executor and always returns the borrowed connection.
     *
     * @param schemaName JDBC schema name
     * @param handler callback that receives the db info result or a reported failure
     */
    public void getDBInfo(String schemaName, Handler<AsyncResult<DBInfo>> handler) {
        standalone(true, null, connection -> DBInfo.read(connection.getMetaData(), schemaName, schemaName, true, true, true, true), handler);
    }

    /**
     * Returns a raw checkout, closing tracked resources and rolling back unfinished work before safe reuse. Stale/duplicate handles cannot release another checkout.
     *
     * @param connection connection for this operation
     */
    public void releaseConnection(Connection connection) {
        sqlPool().releaseConnection(connection);
    }

    /**
     * Borrows a raw JDBC checkout. The boolean overload sets that mode directly; the default uses autoCommit=true. This low-level call may block; close/release the handle after explicit completion.
     *
     * @param handler callback that receives the connection result or a reported failure
     */
    public void getConnection(Handler<AsyncResult<Connection>> handler) {
        getConnectionPool().getConnection(handler);
    }

    /**
     * Borrows a raw JDBC checkout. The boolean overload sets that mode directly; the default uses autoCommit=true. This low-level call may block; close/release the handle after explicit completion.
     *
     * @param autoCommit automatic commit setting
     * @param handler callback that receives the connection result or a reported failure
     */
    public void getConnection(boolean autoCommit, Handler<AsyncResult<Connection>> handler) {
        getConnectionPool().getConnection(autoCommit, handler);
    }

    /**
     * Executes TRUNCATE as a standalone statement. Database-specific implicit commit rules apply.
     *
     * @param tableName table name
     * @param handler callback that receives the SQL operation result result or a reported failure
     */
	public void truncateTable(String tableName, Handler<AsyncResult<SQLOperationResult>> handler) {

		try {
			StringBuilder queryBuilder = new StringBuilder();
			queryBuilder.append("TRUNCATE TABLE ").append(tableName);

			executeStatement(queryBuilder.toString(), null, r -> {
				if (r.succeeded()) {

					handler.handle(Future.succeededFuture(r.result()));
				} else {
					handler.handle(Future.failedFuture(r.cause()));
				}

			});
		} catch (Exception e) {
			e.printStackTrace();
			handler.handle(Future.failedFuture(e));
		}

	}

    /**
     * Returns the configured pool; normal operations use a SQLConnectionPool.
     *
     * @return the pool used to acquire connections
     */
	public ConnectionPool<Connection> getConnectionPool() {
		return connectionPool;
	}

    /**
     * Attaches the SQL pool before concurrent use; existing transactions retain their original pool.
     *
     * @param connectionPool pool used to acquire connections
     */
	public void setConnectionPool(ConnectionPool<Connection> connectionPool) {
		this.connectionPool = connectionPool;
	}

    /**
     * Returns the formatter configured for application date/time conversions.
     *
     * @return the date time formatter
     */
	public DateTimeFormatter getDateTimeFormatter() {
		return dateTimeFormatter;
	}

    /**
     * Sets the formatter used by application date/time conversions.
     *
     * @param dateTimeFormatter new date time formatter
     */
	public void setDateTimeFormatter(DateTimeFormatter dateTimeFormatter) {
		this.dateTimeFormatter = dateTimeFormatter;
	}

    /**
     * Creates a driver SQL Array retaining its connection until Array.free(). Transaction code should use SQLTransaction.createArray instead so array and statements share one connection.
     *
     * @param typeName type name for this operation
     * @param items items for this operation
     * @param handler callback that receives the array result or a reported failure
     */
    public void createArray(String typeName, Object[] items, Handler<AsyncResult<Array>> handler) {
        SQLConnectionPool pool;
        try { pool = sqlPool(); } catch (Throwable error) { SQLExecutors.deliver(handler, Future.failedFuture(error)); return; }
        pool.acquireAsync(true, jdbcExecutor, transactionOptions.getAcquireTimeoutMillis(), pool.getRetriesCount(), acquired -> {
            if (acquired.failed()) { SQLExecutors.deliver(handler, Future.failedFuture(acquired.cause())); return; }
            Array array;
            try {
                array = new OwnedSQLArray(acquired.result().createArrayOf(typeName, items), () -> pool.releaseConnection(acquired.result()));
            } catch (Throwable error) {
                pool.releaseConnection(acquired.result()); SQLExecutors.deliver(handler, Future.failedFuture(error)); return;
            }
            try { handler.handle(Future.succeededFuture(array)); }
            catch (Throwable error) {
                try { array.free(); } catch (Throwable cleanup) { error.addSuppressed(cleanup); }
                SQLExecutors.report(error);
            }
        });
    }

    /** Returns the optional AppRook context used for EventBus progress notifications. */
	public Context getContext() {
		return context;
	}

    /** Attaches an AppRook context. JDBC execution uses the separate JDBC executor. */
	public void setContext(Context context) {
		this.context = context;

	}

    /**
     * Returns the configured cipher for encrypted parameter values.
     *
     * @return the cipher
     */
	public Cipher getCipher() {
		return cipher;
	}

    /**
     * Sets the cipher used by subsequently executed operations.
     *
     * @param cipher new cipher
     */
	public void setCipher(Cipher cipher) {
		this.cipher = cipher;
	}

    /**
     * Returns default casing for materialized query column names.
     *
     * @return the default column letter case
     */
	public LetterCaseType getDefaultColumnLetterCase() {
		return defaultColumnLetterCase;
	}

    /**
     * Sets column-name casing for subsequent queries and new transactions.
     *
     * @param defaultColumnLetterCase new default column letter case
     */
	public void setDefaultColumnLetterCase(LetterCaseType defaultColumnLetterCase) {
		this.defaultColumnLetterCase = defaultColumnLetterCase;
	}

    /**
     * Returns the executor used for blocking JDBC work and result callbacks.
     *
     * @return the JDBC executor
     */
    public Executor getJdbcExecutor() { return jdbcExecutor; }

    /**
     * Sets the JDBC executor before concurrent use. Supply an executor that does not run on context threads.
     *
     * @param executor new JDBC executor
     */
    public void setJdbcExecutor(Executor executor) { jdbcExecutor = Objects.requireNonNull(executor); }

    /**
     * Returns a copy of defaults used by subsequent transactions.
     *
     * @return the transaction options
     */
    public TransactionOptions getTransactionOptions() { return new TransactionOptions(transactionOptions); }

    /**
     * Copies defaults; running transactions retain their original options.
     *
     * @param options new transaction options
     */
    public void setTransactionOptions(TransactionOptions options) { transactionOptions = new TransactionOptions(options); }

    /**
     * Asynchronously starts an explicit transaction with the provider defaults.
     * @param handler receives an exclusive transaction to finalize, or a startup failure
     */
    public void beginTransaction(Handler<AsyncResult<SQLTransaction>> handler) { beginTransaction(transactionOptions, handler); }

    /**
     * Copies the requested options and acquires an exclusive connection. Unsupported
     * settings or a setup deadline fail before work begins. Finalize the delivered handle
     * with commit, rollback or close.
     * @param requested non-null transaction settings
     * @param handler receives the transaction or a startup failure
     */
    public void beginTransaction(TransactionOptions requested, Handler<AsyncResult<SQLTransaction>> handler) {
        TransactionOptions options = new TransactionOptions(requested);
        SQLConnectionPool pool;
        try { pool = sqlPool(); } catch (Throwable error) { SQLExecutors.deliver(handler, Future.failedFuture(error)); return; }
        AtomicBoolean completed = new AtomicBoolean();
        AtomicReference<Connection> beginning = new AtomicReference<>();
        var setupDeadline = SQLExecutors.TIMER.schedule(() -> SQLExecutors.CONTROL.execute(() -> {
            if (!completed.compareAndSet(false, true)) return;
            Connection late = beginning.get();
            if (late != null) pool.abortConnection(late);
            SQLExecutors.deliver(handler, Future.failedFuture(new SQLTransactionException("begin-timeout",
                    TransactionOutcome.NOT_STARTED, new TimeoutException("Transaction setup timed out"))));
        }), options.getAcquireTimeoutMillis(), TimeUnit.MILLISECONDS);
        pool.acquireAsync(false, jdbcExecutor, options.getAcquireTimeoutMillis(), Integer.MAX_VALUE, acquired -> {
            if (acquired.failed()) {
                if (completed.compareAndSet(false, true)) {
                    setupDeadline.cancel(false); SQLExecutors.deliver(handler, Future.failedFuture(
                            new SQLTransactionException("acquire", TransactionOutcome.NOT_STARTED, acquired.cause())));
                }
                return;
            }
            Connection connection = acquired.result(); SQLTransaction transaction;
            beginning.set(connection);
            if (completed.get()) { pool.discardConnection(connection); return; }
            try {
                DatabaseMetaData metadata = connection.getMetaData();
                if (!metadata.supportsTransactions()) throw new SQLFeatureNotSupportedException("Database does not support transactions");
                if (options.getIsolation() != null) {
                    if (!metadata.supportsTransactionIsolationLevel(options.getIsolation()))
                        throw new SQLFeatureNotSupportedException("Requested transaction isolation is not supported");
                    connection.setTransactionIsolation(options.getIsolation());
                }
                if (options.getReadOnly() != null) connection.setReadOnly(options.getReadOnly());
                transaction = new SQLTransaction(pool, connection, jdbcExecutor, options, cipher, defaultColumnLetterCase);
            } catch (Throwable error) {
                pool.discardConnection(connection);
                if (completed.compareAndSet(false, true)) {
                    setupDeadline.cancel(false); SQLExecutors.deliver(handler, Future.failedFuture(
                            new SQLTransactionException("begin", TransactionOutcome.NOT_STARTED, error)));
                }
                return;
            }
            if (!completed.compareAndSet(false, true)) { transaction.cancel(ignored -> { }); return; }
            setupDeadline.cancel(false);
            try { handler.handle(Future.succeededFuture(transaction)); }
            catch (Throwable error) { transaction.setRollbackOnly(error); SQLExecutors.report(error); }
        });
    }

    /**
     * Runs a managed asynchronous body with the configured transaction defaults.
     * All related SQL must use the supplied transaction. This example reads a customer
     * ID from an order and uses that result as the next update's parameter. The provider
     * and application tables already exist.
     * <pre>{@code
     * provider.setDefaultColumnLetterCase(LetterCaseType.LOWER);
     * long orderId = 42L;
     * provider.<Long>withTransaction((tx, done) -> {
     *     tx.executeQuery("select customer_id from orders where id = ?",
     *         QueryParameter.create().addLong(orderId), selected -> {
     *             if (selected.failed()) {
     *                 done.tryFail(selected.cause()); // SQL failure also requests rollback.
     *                 return;
     *             }
     *             try {
     *                 var rows = selected.result().toJsonArray();
     *                 if (rows.isEmpty()) {
     *                     done.tryFail("Order not found"); // End this scope with rollback.
     *                     return;
     *                 }
     *                 // The first query's result becomes the next query's parameter.
     *                 long customerId = rows.getFirst().getLong("customer_id");
     *                 tx.executeUpdate("update customers set last_order_id = ? where id = ?",
     *                     QueryParameter.create().addLong(orderId).addLong(customerId), updated -> {
     *                         if (updated.failed()) {
     *                             done.tryFail(updated.cause()); // Roll back earlier writes too.
     *                         } else if (updated.result().getAffectedRowCount() != 1) {
     *                             done.tryFail("Customer update rejected");
     *                         } else {
     *                             // Last required step succeeded: request commit and return its value.
     *                             done.tryComplete(customerId);
     *                         }
     *                     });
     *             } catch (Exception error) {
     *                 done.tryFail(error); // Application/conversion failure requests rollback.
     *             }
     *         });
     * }, completed -> {
     *     // Database finalization and connection cleanup have finished.
     *     if (completed.succeeded()) {
     *         System.out.println("Committed customer: " + completed.result());
     *     } else {
     *         System.err.println(completed.cause());
     *         if (completed.cause() instanceof SQLTransactionException error) {
     *             System.err.println("Database outcome: " + error.getOutcome());
     *         }
     *     }
     * });
     * }</pre>
     *
     * <p>Complete the Promise only after the last required SQL callback. Success requests
     * commit; failure requests rollback of all writes in this scope. Returning from the
     * body does not commit, and a successful Promise cannot override an earlier SQL error.
     * Do not call manual commit/rollback or standalone provider SQL methods in this scope.
     * The outer handler runs after finalization and pool cleanup. Its success confirms
     * commit; on failure, inspect {@link SQLTransactionException#getOutcome()} because
     * COMMITTED and UNKNOWN are different from a confirmed ROLLED_BACK outcome.
     *
     * @param <T> value returned by successful work after its commit is confirmed
     * @param work asynchronous transaction body that settles the supplied Promise
     * @param handler receives the committed value or the final transaction failure
     * @see #withTransaction(TransactionOptions, TransactionWork, Handler)
     */
    public <T> void withTransaction(TransactionWork<T> work, Handler<AsyncResult<T>> handler) {
        withTransaction(transactionOptions, work, handler);
    }

    /**
     * Commits when the work Promise succeeds, or rolls back on failed work/SQL/timeout.
     * The outer handler waits for finalization and pool cleanup. SQLTransactionException
     * distinguishes a confirmed rollback, committed cleanup failure and uncertain outcome.
     * Complete the supplied Promise instead of calling manual commit/rollback in this scope.
     *
     * <p>Use the result-dependent query example in
     * {@link #withTransaction(TransactionWork, Handler)} with {@code options} as the
     * first argument: {@code provider.<Long>withTransaction(options, (tx, done) -> ...,
     * completed -> ...)}. Read the first query's result inside its callback, then pass
     * that value into the next {@code tx} query. Call {@code done.tryComplete(value)}
     * only after the final required SQL succeeds to request commit. Call
     * {@code done.tryFail(error)} for missing data or application errors to request
     * rollback; SQL failures also request rollback automatically. Returning from the
     * body does not commit. This overload changes transaction settings, not that flow.
     *
     * @param <T> value returned by successful work after its commit is confirmed
     * @param options transaction settings copied before acquisition and setup
     * @param work asynchronous transaction body that settles the supplied Promise
     * @param handler receives the committed value or the final transaction failure
     * @see #withTransaction(TransactionWork, Handler)
     */
    public <T> void withTransaction(TransactionOptions options, TransactionWork<T> work, Handler<AsyncResult<T>> handler) {
        Objects.requireNonNull(work); Objects.requireNonNull(handler);
        beginTransaction(options, begun -> {
            if (begun.failed()) { SQLExecutors.deliver(handler, Future.failedFuture(begun.cause())); return; }
            SQLTransaction transaction = begun.result(); transaction.setManaged();
            Promise<T> body = Promise.promise(); AtomicReference<T> value = new AtomicReference<>();
            transaction.onComplete(completed -> SQLExecutors.deliver(handler, completed.failed()
                    ? Future.failedFuture(completed.cause()) : completed.result() == TransactionOutcome.COMMITTED
                    ? Future.succeededFuture(value.get()) : Future.failedFuture(new SQLTransactionException("work",
                            completed.result(), new IllegalStateException("Managed transaction did not commit")))));
            body.onComplete(result -> {
                if (result.succeeded()) value.set(result.result());
                transaction.finishManaged(result.succeeded(), result.cause());
            });
            try { work.run(transaction, body); }
            catch (Throwable error) { body.tryFail(error); transaction.setRollbackOnly(error); }
        });
    }

    /** Requires SQL pool lifecycle support rather than silently leaking a foreign pool connection. */
    private SQLConnectionPool sqlPool() {
        if (!(connectionPool instanceof SQLConnectionPool pool)) throw new IllegalStateException("A SQLConnectionPool is required");
        return pool;
    }

    /**
     * Applies session state on the tracked connection before a standalone query, update, batch, or metadata read.
     * The SQL argument is null for metadata reads. Close any JDBC resources created here and leave the connection open.
     *
     * @param connection connection for this operation
     * @param sql SQL for this operation
     * @throws SQLException the JDBC driver reports a database or connection error
     */
    protected void beforeStandaloneConnectionWork(Connection connection, String sql) throws SQLException { }

    /**
     * Clears session state before the tracked connection returns to the pool, including after failed setup or work.
     * Throw if cleanup cannot be verified so the pool discards the connection.
     *
     * @param connection connection for this operation
     * @param sql SQL for this operation
     * @throws SQLException the JDBC driver reports a database or connection error
     */
    protected void afterStandaloneConnectionWork(Connection connection, String sql) throws SQLException { }

    /** Executes one standalone operation and completes only after deterministic resource cleanup. */
    private <T> void standalone(boolean autoCommit, String sql, ConnectionWork<? extends T> work, Handler<AsyncResult<T>> handler) {
        SQLConnectionPool pool;
        try { pool = sqlPool(); } catch (Throwable error) { SQLExecutors.deliver(handler, Future.failedFuture(error)); return; }
        pool.acquireTrackedAsync(autoCommit, jdbcExecutor, transactionOptions.getAcquireTimeoutMillis(), pool.getRetriesCount(), acquired -> {
            if (acquired.failed()) { handler.handle(Future.failedFuture(acquired.cause())); return; }
            Connection connection = acquired.result();
            T value = null;
            Throwable failure = null;
            try {
                beforeStandaloneConnectionWork(connection, sql);
                value = work.run(connection);
            } catch (Throwable error) { failure = error; }
            Throwable cleanupFailure = null;
            try { afterStandaloneConnectionWork(connection, sql); }
            catch (Throwable cleanup) { cleanupFailure = cleanup; }
            boolean uncertain = failure instanceof SQLTransactionException transactionError
                    && transactionError.getOutcome() == TransactionOutcome.UNKNOWN;
            boolean discard = uncertain || SQLConnectionPool.isConnectionFailure(failure);
            try { pool.finishConnection(connection, discard, autoCommit, cleanupFailure); }
            catch (Throwable cleanup) {
                if (failure == null) failure = cleanup;
                else if (failure != cleanup) failure.addSuppressed(cleanup);
            }
            handler.handle(failure == null ? Future.succeededFuture(value) : Future.failedFuture(failure));
        });
    }

    /** Executes legacy independent chunks; failed chunks roll back before another chunk starts. */
    private List<SQLOperationResult> legacyBatch(Connection connection, String sql, List<QueryParameter> values,
            int batchSize, String address, boolean continueOnError) throws Exception {
        int size = SQLExecution.chunkSize(batchSize, values.size());
        long started = System.nanoTime(); long affected = 0; boolean failed = false;
        List<SQLOperationResult> results = new ArrayList<>();
        for (int offset = 0, number = 1; offset < values.size(); offset += size, number++) {
            long chunkStart = System.nanoTime(); SQLBatchResult executed;
            try {
                // Preserve generated sequence offsets even though every chunk uses a fresh statement.
                List<QueryParameter> chunk = values.subList(offset, Math.min(values.size(), offset + size));
                executed = executeLegacyChunk(connection, sql, chunk, offset);
            } catch (Throwable error) {
                try { connection.rollback(); }
                catch (Throwable rollback) { error.addSuppressed(rollback); throw new SQLTransactionException("rollback", TransactionOutcome.UNKNOWN, error); }
                failed = true;
                SQLOperationResult result = SQLOperationResult.create(ExecutionStatus.FAIL, 0,
                        "Batch " + number + " rolled back", SQLExecution.elapsed(chunkStart), number, error);
                results.add(result); publishBatch(address, result);
                if (!continueOnError) throw new BatchOperationException(values.size(), batchSize, number, error);
                continue;
            }
            try { connection.commit(); }
            catch (Throwable error) { throw new SQLTransactionException("commit", TransactionOutcome.UNKNOWN, error); }
            long count = executed.getAffectedRowCount();
            affected = affected < 0 || count < 0 ? Statement.SUCCESS_NO_INFO : affected + count;
            SQLOperationResult result = SQLOperationResult.create(ExecutionStatus.SUCCESS, count,
                    "Batch " + number + " committed", SQLExecution.elapsed(chunkStart), number);
            results.add(result); publishBatch(address, result);
        }
        results.add(SQLOperationResult.create(failed ? ExecutionStatus.FAIL : ExecutionStatus.SUCCESS, affected,
                failed ? "Completed with rolled-back failed chunks" : "All chunks committed", SQLExecution.elapsed(started)));
        return results;
    }

    /** Binds a legacy chunk with its original row offset and closes resources before commit. */
    private SQLBatchResult executeLegacyChunk(Connection connection, String sql, List<QueryParameter> chunk, int offset) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < chunk.size(); i++) {
                SQLExecution.bind(statement, chunk.get(i), cipher, offset + i); statement.addBatch();
            }
            long[] counts = statement.executeLargeBatch();
            for (long count : counts) if (count == Statement.EXECUTE_FAILED)
                throw new BatchUpdateException("Driver reported failed batch entry", null, 0, counts, null);
            return new SQLBatchResult(counts);
        }
    }

    /** Progress publication follows a settled chunk and cannot reclassify its database outcome. */
    private void publishBatch(String address, SQLOperationResult result) {
        if (address == null || address.isEmpty() || context == null || context.eventBus() == null) return;
        try { context.eventBus().publish(address, Json.encode(result)); }
        catch (Throwable error) { SQLExecutors.report(error); }
    }

    /** Internal operation on an already borrowed connection. */
    @FunctionalInterface private interface ConnectionWork<T> {
        /** Executes without acquiring or returning this connection. */
        T run(Connection connection) throws Exception;
    }
}
