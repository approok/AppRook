package com.approok.provider.core.sql;

import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.async.Promise;
import com.approok.core.json.JsonObject;
import com.approok.provider.core.sql.types.LetterCaseType;
import com.approok.security.Cipher;

/**
 * One exclusive JDBC connection across asynchronous SQL steps. Calls are serialized in
 * accepted order; callbacks may submit dependent work. Commit waits for accepted work,
 * while rollback/cancel skips queued work. No connection is replaced inside a transaction.
 * A late JDBC success after cancellation or a deadline is delivered as a failed step.
 *
 * <p>This example reads a customer ID from an order and uses that returned value in
 * the next update. Both queries use {@code tx}, so they share one connection.
 * The provider and application tables already exist; column names are normalized
 * before starting the transaction.
 * <pre>{@code
 * provider.setDefaultColumnLetterCase(LetterCaseType.LOWER);
 * long orderId = 42L;
 * provider.beginTransaction(started -> {
 *     if (started.failed()) {
 *         System.err.println(started.cause());
 *         return;
 *     }
 *     SQLTransaction tx = started.result();
 *     // Observe automatic rollback too; a failed SQL callback is not final cleanup.
 *     tx.onComplete(finished -> {
 *         if (finished.failed()) {
 *             System.err.println(finished.cause());
 *             if (finished.cause() instanceof SQLTransactionException error) {
 *                 System.err.println("Database outcome: " + error.getOutcome());
 *             }
 *         }
 *     });
 *     tx.executeQuery("select customer_id from orders where id = ?",
 *         QueryParameter.create().addLong(orderId), selected -> {
 *             if (selected.failed()) return; // SQL failure automatically requests rollback.
 *             try {
 *                 var rows = selected.result().toJsonArray();
 *                 if (rows.isEmpty()) {
 *                     // Nothing to update: explicitly end this scope with rollback.
 *                     tx.rollback(rolledBack -> {
 *                         if (rolledBack.succeeded()) {
 *                             System.out.println("Order not found; rollback completed.");
 *                         }
 *                     });
 *                     return;
 *                 }
 *                 // The first query's result becomes the next query's parameter.
 *                 long customerId = rows.getFirst().getLong("customer_id");
 *                 tx.executeUpdate("update customers set last_order_id = ? where id = ?",
 *                     QueryParameter.create().addLong(orderId).addLong(customerId), updated -> {
 *                         if (updated.failed()) return; // Earlier writes roll back too.
 *                         if (updated.result().getAffectedRowCount() != 1) {
 *                             tx.setRollbackOnly(new IllegalStateException("Customer update rejected"));
 *                             return;
 *                         }
 *                         // Commit only after the last required SQL callback succeeds.
 *                         tx.commit(committed -> {
 *                             if (committed.succeeded()) System.out.println("Commit completed.");
 *                             // The onComplete observer above reports final failures.
 *                         });
 *                     });
 *             } catch (Exception error) {
 *                 tx.setRollbackOnly(error); // Preserve the cause and request rollback.
 *             }
 *         });
 * });
 * }</pre>
 *
 * <p>The batch example below first inserts row 100 with an ordinary query, then
 * executes four batch rows in chunks of two. Assume a transactional {@code items}
 * table with primary key {@code id}, numeric column {@code amount}, and IDs
 * 100-103 unused before the example. The third batch row deliberately repeats
 * ID 102, so the second chunk fails after the first chunk has succeeded.
 * <pre>{@code
 * provider.beginTransaction(started -> {
 *     if (started.failed()) {
 *         System.err.println(started.cause());
 *         return;
 *     }
 *     SQLTransaction tx = started.result();
 *     tx.onComplete(finished -> {
 *         if (finished.failed()) {
 *             System.err.println(finished.cause());
 *             if (finished.cause() instanceof SQLTransactionException error) {
 *                 if (error.getOutcome() == TransactionOutcome.ROLLED_BACK) {
 *                     // Final rollback is confirmed: row 100 and all batch inserts are gone.
 *                     System.out.println("Earlier query and entire batch rolled back.");
 *                 } else {
 *                     System.err.println("Database outcome: " + error.getOutcome());
 *                 }
 *             }
 *         }
 *     });
 *     tx.executeUpdate("insert into items(id, amount) values (?, ?)",
 *         QueryParameter.create().addLong(100L).addInt(10), inserted -> {
 *             if (inserted.failed()) return; // Automatic rollback; observe onComplete.
 *             tx.executeBatch("insert into items(id, amount) values (?, ?)",
 *                 java.util.List.of(
 *                     QueryParameter.create().addLong(101L).addInt(20),
 *                     QueryParameter.create().addLong(102L).addInt(30),
 *                     QueryParameter.create().addLong(102L).addInt(40), // Duplicate key: row 3 fails.
 *                     QueryParameter.create().addLong(103L).addInt(50)),
 *                 2, batch -> {
 *                     if (batch.failed()) {
 *                         // Rollback is already requested for row 100 AND every batch chunk.
 *                         // Wait for onComplete above before treating rollback as confirmed.
 *                         return;
 *                     }
 *                     // Reached only if all rows succeed, e.g. after fixing the duplicate ID.
 *                     tx.commit(committed -> {
 *                         if (committed.succeeded()) System.out.println("Query and batch committed together.");
 *                         // onComplete reports any final failure.
 *                     });
 *                 });
 *         });
 * });
 * }</pre>
 *
 * <p>A successful batch chunk is still pending; it never commits independently
 * inside this transaction. The duplicate-key error rolls back the earlier
 * ordinary insert and all successful batch work, including earlier chunks.
 * A driver may attempt later rows before reporting its batch error; those writes
 * belong to the same rollback too. Fix the duplicate ID to commit the earlier
 * query and the entire batch together. This differs from standalone provider
 * batch methods, whose successful chunks can commit independently.
 *
 * <p>For a result-dependent batch, read the customer ID first and put that returned
 * ID into every batch row. In the next example, the same transaction also updates
 * the customer before running the batch. Assume order 42 and its customer already
 * exist, and a transactional {@code customer_events} table has columns
 * {@code id} (primary key), {@code customer_id} and {@code order_id}. Event IDs
 * 101-103 must be unused before the example. All participating tables must support
 * transactions. The third batch row deliberately repeats event ID 102.
 * <pre>{@code
 * provider.setDefaultColumnLetterCase(LetterCaseType.LOWER);
 * long orderId = 42L;
 * provider.beginTransaction(started -> {
 *     if (started.failed()) {
 *         System.err.println(started.cause());
 *         return;
 *     }
 *     SQLTransaction tx = started.result();
 *     tx.onComplete(finished -> {
 *         if (finished.failed()) {
 *             System.err.println(finished.cause());
 *             if (finished.cause() instanceof SQLTransactionException error) {
 *                 if (error.getOutcome() == TransactionOutcome.ROLLED_BACK) {
 *                     // The customer update and every event insert have been undone.
 *                     System.out.println("Customer update and dependent batch rolled back.");
 *                 } else {
 *                     System.err.println("Database outcome: " + error.getOutcome());
 *                 }
 *             }
 *         }
 *     });
 *     tx.executeQuery("select customer_id from orders where id = ?",
 *         QueryParameter.create().addLong(orderId), selected -> {
 *             if (selected.failed()) return; // Automatic rollback; wait for onComplete.
 *             try {
 *                 var rows = selected.result().toJsonArray();
 *                 if (rows.isEmpty()) {
 *                     tx.setRollbackOnly(new IllegalStateException("Order not found"));
 *                     return;
 *                 }
 *                 long customerId = rows.getFirst().getLong("customer_id");
 *                 // Each row uses customerId returned by the first query, not a fixed ID.
 *                 var events = java.util.List.of(
 *                     QueryParameter.create().addLong(101L).addLong(customerId).addLong(orderId),
 *                     QueryParameter.create().addLong(102L).addLong(customerId).addLong(orderId),
 *                     QueryParameter.create().addLong(102L).addLong(customerId).addLong(orderId), // Row 3 fails.
 *                     QueryParameter.create().addLong(103L).addLong(customerId).addLong(orderId));
 *                 tx.executeUpdate("update customers set last_order_id = ? where id = ?",
 *                     QueryParameter.create().addLong(orderId).addLong(customerId), updated -> {
 *                         if (updated.failed()) return; // Automatic rollback.
 *                         if (updated.result().getAffectedRowCount() != 1) {
 *                             tx.setRollbackOnly(new IllegalStateException("Customer update rejected"));
 *                             return;
 *                         }
 *                         tx.executeBatch("insert into customer_events(id, customer_id, order_id) values (?, ?, ?)",
 *                             events, 2, batch -> {
 *                                 if (batch.failed()) return; // Rollback includes the earlier customer update.
 *                                 // Only the complete batch's success permits a final commit.
 *                                 tx.commit(committed -> {
 *                                     if (committed.succeeded()) System.out.println("Committed customer: " + customerId);
 *                                     // onComplete above reports any final failure.
 *                                 });
 *                             });
 *                     });
 *             } catch (Exception error) {
 *                 tx.setRollbackOnly(error);
 *             }
 *         });
 * });
 * }</pre>
 *
 * <p>Event rows 101 and 102 can execute successfully in the first chunk, but remain
 * uncommitted. The duplicate in the second chunk requests rollback of the whole
 * scope: the earlier customer update and all event inserts are undone, including
 * any later rows the driver attempted. The first SELECT itself has no writes to
 * undo. Wait for {@link #onComplete(Handler)} and a ROLLED_BACK outcome to confirm
 * rollback. Replace the third event ID with unused ID 104 to exercise the commit
 * path, keeping the customer ID from the first query in every row.
 *
 * <p>Updates stay pending until commit succeeds. SQL errors automatically request
 * rollback; application errors can use {@link #setRollbackOnly(Throwable)} to do
 * the same while preserving their cause. An explicit {@link #rollback(Handler)}
 * or {@link #closeAsync(Handler)} also rolls back unfinished work. Final callbacks
 * run after finalization and connection cleanup. On failure, inspect
 * {@link SQLTransactionException#getOutcome()}: a committed cleanup failure is
 * still {@link TransactionOutcome#COMMITTED}, while a lost commit reply can be
 * {@link TransactionOutcome#UNKNOWN}; neither means a confirmed rollback.
 *
 * <p>Inside {@link SQLProvider#withTransaction(TransactionWork, Handler)}, complete
 * the supplied Promise instead of calling commit or rollback yourself. Calling
 * standalone methods on the provider starts independent work outside this scope.
 *
 * <p>
 * Direct transaction-control SQL, DDL, stored procedures that commit internally and independent databases are outside
 * this transaction's atomicity guarantee. Savepoints and nested scopes are not supported.
 */
public final class SQLTransaction {
    /** Observable transaction lifecycle; database outcome is reported separately. */
    public enum State {
        /** Accepts new operations. */ ACTIVE,
        /** A previous step failed; only rollback is allowed. */ ROLLBACK_ONLY,
        /** JDBC commit is in flight. */ COMMITTING,
        /** JDBC rollback is in flight. */ ROLLING_BACK,
        /** The database has answered and resources are being reset or discarded. */ CLEANING,
        /** Final completion has been reported exactly once. */ CLOSED
    }
    private final SQLConnectionPool pool;
    private final Connection connection;
    private final Executor executor;
    private final TransactionOptions options;
    private final Cipher cipher;
    private final LetterCaseType letterCase;
    private final Deque<Runnable> queue = new ArrayDeque<>();
    private final Promise<TransactionOutcome> completion = Promise.promise();
    private final AtomicBoolean terminal = new AtomicBoolean();
    private final List<ScheduledFuture<?>> timers = new ArrayList<>();
    private volatile State state = State.ACTIVE;
    private volatile TransactionOutcome outcome = TransactionOutcome.NOT_STARTED;
    private volatile TransactionOutcome acknowledgedOutcome = TransactionOutcome.UNKNOWN;
    private volatile Statement runningStatement;
    private volatile Task<?> runningTask;
    private volatile Throwable failure;
    private volatile long lastActivity = System.nanoTime();
    private volatile boolean managed;
    private boolean draining;
    private boolean accepting = true;
    private boolean skipQueued;
    private Boolean finalCommit;
    private boolean watchdogStarted;

    /** Attaches an initialized connection; only SQLProvider creates transaction handles. */
    SQLTransaction(SQLConnectionPool pool, Connection connection, Executor executor, TransactionOptions options,
            Cipher cipher, LetterCaseType letterCase) {
        this.pool = pool; this.connection = connection; this.executor = executor;
        this.options = new TransactionOptions(options); this.cipher = cipher; this.letterCase = letterCase;
        if (options.getTimeoutMillis() > 0) addTimer(SQLExecutors.TIMER.schedule(
                () -> cancelWith(new TimeoutException("Transaction lifetime expired")), options.getTimeoutMillis(), TimeUnit.MILLISECONDS));
        if (options.getIdleTimeoutMillis() > 0) addTimer(SQLExecutors.TIMER.scheduleWithFixedDelay(() -> {
            synchronized (this) {
                if (draining || !accepting || terminal.get()) return;
            }
            if (TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - lastActivity) >= options.getIdleTimeoutMillis())
                cancelWith(new TimeoutException("Transaction idle timeout expired"));
        }, options.getIdleTimeoutMillis(), Math.max(10, options.getIdleTimeoutMillis()), TimeUnit.MILLISECONDS));
    }

    /**
     * Returns current lifecycle state without performing JDBC work.
     *
     * @return the state
     */
    public State getState() { return state; }
    /**
     * Returns final database outcome; NOT_STARTED means no final answer is available yet.
     *
     * @return the outcome
     */
    public TransactionOutcome getOutcome() { return outcome; }
    /**
     * Observes final completion, including automatic rollback after an abandoned/failed scope.
     * A SQL step's failure callback can arrive before rollback finishes; use this observer
     * to learn the final outcome after connection cleanup, as shown in the class example.
     *
     * @param handler callback that receives the transaction outcome result or a reported failure
     */
    public void onComplete(Handler<AsyncResult<TransactionOutcome>> handler) {
        completion.onComplete(result -> SQLExecutors.deliver(handler, result));
    }

    /**
     * Executes and materializes a query on this transaction's connection.
     *
     * @param sql SQL for this operation
     * @param parameters parameters for this operation
     * @param handler callback that receives the query result result or a reported failure
     */
    public void executeQuery(String sql, QueryParameter parameters, Handler<AsyncResult<QueryResult>> handler) {
        executeQuery(sql, null, null, cipher, parameters, letterCase, handler);
    }
    /**
     * Executes a query without parameters on this transaction's connection.
     *
     * @param sql SQL for this operation
     * @param handler callback that receives the query result result or a reported failure
     */
    public void executeQuery(String sql, Handler<AsyncResult<QueryResult>> handler) { executeQuery(sql, null, handler); }
    /**
     * Executes with the provider's supported type overrides, decryption and column casing.
     *
     * @param sql SQL for this operation
     * @param types types for this operation
     * @param encrypted encrypted for this operation
     * @param queryCipher query cipher for this operation
     * @param parameters parameters for this operation
     * @param casing casing for this operation
     * @param handler callback that receives the query result result or a reported failure
     */
    public void executeQuery(String sql, JsonObject types, List<String> encrypted, Cipher queryCipher,
            QueryParameter parameters, LetterCaseType casing, Handler<AsyncResult<QueryResult>> handler) {
        submit(() -> SQLExecution.query(connection, sql, parameters, types, encrypted, queryCipher,
                casing == null ? letterCase : casing, this::observeStatement), handler);
    }
    /**
     * Executes a row-limited query using the supplied provider's dialect.
     *
     * @param dialect dialect for this operation
     * @param sql SQL for this operation
     * @param offset offset at which to start
     * @param limit limit for this operation
     * @param parameters parameters for this operation
     * @param handler callback that receives the query result result or a reported failure
     */
    public void executeQuery(SQLProvider dialect, String sql, long offset, long limit, QueryParameter parameters,
            Handler<AsyncResult<QueryResult>> handler) {
        executeQuery(dialect.generateSeekQuery(sql, offset, limit), parameters, handler);
    }
    /**
     * Executes INSERT/UPDATE/DELETE without committing; null parameters still execute SQL.
     *
     * @param sql SQL for this operation
     * @param parameters parameters for this operation
     * @param handler callback that receives the SQL update result result or a reported failure
     */
    public void executeUpdate(String sql, QueryParameter parameters, Handler<AsyncResult<SQLUpdateResult>> handler) {
        submit(() -> SQLExecution.update(connection, sql, parameters, cipher, false, this::observeStatement), handler);
    }
    /**
     * Executes an insert and copies JDBC generated keys before closing its statement.
     *
     * @param sql SQL for this operation
     * @param parameters parameters for this operation
     * @param handler callback that receives the SQL update result result or a reported failure
     */
    public void executeInsert(String sql, QueryParameter parameters, Handler<AsyncResult<SQLUpdateResult>> handler) {
        submit(() -> SQLExecution.update(connection, sql, parameters, cipher, true, this::observeStatement), handler);
    }
    /**
     * Executes an update with the familiar provider method name, still without committing.
     *
     * @param sql SQL for this operation
     * @param parameters parameters for this operation
     * @param handler callback that receives the SQL operation result result or a reported failure
     */
    public void executeStatement(String sql, QueryParameter parameters, Handler<AsyncResult<SQLOperationResult>> handler) {
        executeUpdate(sql, parameters, result -> deliverStep(handler, result.succeeded()
                ? Future.succeededFuture(result.result()) : Future.failedFuture(result.cause())));
    }
    /**
     * Inserts a single row using provider column/parameter conventions without committing.
     *
     * @param table table for this operation
     * @param columns columns for this operation
     * @param values values for this operation
     * @param handler callback that receives the SQL update result result or a reported failure
     */
    public void insertRow(String table, QueryParameter columns, QueryParameter values,
            Handler<AsyncResult<SQLUpdateResult>> handler) {
        try { executeUpdate(SQLExecution.insert(table, columns), values, handler); }
        catch (Throwable error) { failWork(error); SQLExecutors.deliver(handler, Future.failedFuture(error)); }
    }
    /**
     * Executes batch chunks on this connection; only commit() can make them permanent.
     * A failed chunk rolls back the whole transaction, including earlier ordinary
     * queries and successful chunks. See the class's batch rollback example.
     *
     * @param sql SQL for this operation
     * @param values values for this operation
     * @param batchSize number of entries per batch
     * @param handler callback that receives the SQL batch result result or a reported failure
     * @see #executeBatch(String, List, int, Handler)
     */
    public void executeBatchStatement(String sql, List<QueryParameter> values, int batchSize,
            Handler<AsyncResult<SQLBatchResult>> handler) {
        executeBatch(sql, values, batchSize, handler);
    }
    /**
     * Executes batch chunks with whole-transaction rollback on any error. Chunk size
     * controls execution grouping, never intermediate commits. The class example
     * inserts one row normally, then fails the third batch row with a duplicate key:
     * the earlier query and all successful chunks are rolled back together.
     * Its result-dependent batch example also reads a customer ID and binds it into
     * every batch row; a batch error rolls back the preceding customer update too.
     * Drivers may attempt more entries before reporting failure. Observe
     * {@link #onComplete(Handler)} for confirmed rollback after finalization and cleanup;
     * this step's failure callback can arrive earlier. A successful batch still
     * needs explicit commit, or completion of its managed work Promise.
     *
     * @param sql SQL for this operation
     * @param values values for this operation
     * @param batchSize number of entries per batch
     * @param handler callback that receives the SQL batch result result or a reported failure
     */
    public void executeBatch(String sql, List<QueryParameter> values, int batchSize,
            Handler<AsyncResult<SQLBatchResult>> handler) {
        submit(() -> SQLExecution.batch(connection, sql, values, batchSize, cipher, this::observeStatement), handler);
    }
    /**
     * Inserts multiple rows without intermediate commits, even across batch chunks.
     *
     * @param table table for this operation
     * @param columns columns for this operation
     * @param values values for this operation
     * @param batchSize number of entries per batch
     * @param handler callback that receives the SQL batch result result or a reported failure
     */
    public void insertRows(String table, QueryParameter columns, List<QueryParameter> values, int batchSize,
            Handler<AsyncResult<SQLBatchResult>> handler) {
        try { executeBatch(SQLExecution.insert(table, columns), values, batchSize, handler); }
        catch (Throwable error) { failWork(error); SQLExecutors.deliver(handler, Future.failedFuture(error)); }
    }

    /**
     * Creates a driver array on this transaction's connection; it is freed during final cleanup.
     *
     * @param typeName type name for this operation
     * @param values values for this operation
     * @param handler callback that receives the array result or a reported failure
     */
    public void createArray(String typeName, Object[] values, Handler<AsyncResult<Array>> handler) {
        submit(() -> connection.createArrayOf(typeName, values), handler);
    }

    /**
     * Requests one final commit after accepted operations finish. Repeated commits observe
     * the same result; commit after rollback is rejected. Managed bodies complete their Promise instead.
     *
     * <p>Call this from the last required SQL callback after checking its result, as in
     * the class example. A successful handler confirms commit and connection cleanup.
     * A failed handler can still carry a COMMITTED or UNKNOWN outcome; inspect
     * {@link SQLTransactionException#getOutcome()} before assuming rollback or retrying.
     *
     * @param handler callback that receives the transaction outcome result or a reported failure
     * @see #onComplete(Handler)
     */
    public void commit(Handler<AsyncResult<TransactionOutcome>> handler) { finish(true, handler, false); }
    /**
     * Requests rollback and rejects/skips later work. Repeated rollbacks observe the same result.
     * The class example calls this when its first query finds no order. A successful
     * handler confirms rollback and connection cleanup; earlier writes in this scope
     * are undone. SQL errors already request rollback automatically. For an application
     * error whose cause should be retained, use {@link #setRollbackOnly(Throwable)}.
     *
     * @param handler callback that receives the transaction outcome result or a reported failure
     * @see #onComplete(Handler)
     */
    public void rollback(Handler<AsyncResult<TransactionOutcome>> handler) { finish(false, handler, false); }
    /**
     * Rolls back an unfinished transaction; after final completion it only observes that outcome.
     *
     * @param handler callback that receives the transaction outcome result or a reported failure
     */
    public void closeAsync(Handler<AsyncResult<TransactionOutcome>> handler) {
        boolean observe;
        synchronized (this) { observe = finalCommit != null || terminal.get(); }
        if (observe) { onComplete(handler); return; }
        finish(false, handler, false);
    }
    /**
     * Requests cancellation; completion waits for rollback or bounded discard and may report UNKNOWN.
     *
     * @param handler callback that receives the transaction outcome result or a reported failure
     */
    public void cancel(Handler<AsyncResult<TransactionOutcome>> handler) {
        onComplete(handler); cancelWith(new CancellationException("Transaction cancelled by caller"));
    }
    /**
     * Marks the transaction failed and automatically rolls back, preserving the first failure.
     *
     * @param cause new rollback only
     */
    public void setRollbackOnly(Throwable cause) { failWork(Objects.requireNonNull(cause)); }

    /** Restricts manual finalization while withTransaction owns the work Promise. */
    void setManaged() { managed = true; }
    /** Finalizes a managed body after its asynchronous Promise settles. */
    void finishManaged(boolean commit, Throwable error) {
        if (error != null) failWork(error);
        finish(commit, ignored -> { }, true);
    }

    /** Accepts one operation, with a bounded per-transaction queue and no concurrent JDBC calls. */
    private <T> void submit(SQLTask<T> work, Handler<AsyncResult<T>> handler) {
        Task<T> task = new Task<>(work, Objects.requireNonNull(handler));
        Throwable rejected = null; boolean start = false;
        synchronized (this) {
            if (!accepting || terminal.get()) rejected = new IllegalStateException("Transaction no longer accepts SQL");
            else if (queue.size() >= 256) rejected = new RejectedExecutionException("Transaction queue is full");
            else { queue.addLast(task); lastActivity = System.nanoTime(); if (!draining) { draining = true; start = true; } }
        }
        if (rejected != null) {
            if (rejected instanceof RejectedExecutionException) failWork(rejected);
            SQLExecutors.deliver(handler, Future.failedFuture(rejected));
        }
        else if (start) startDrain();
    }
    /** Runs accepted operations on the JDBC executor; submission failure still releases the lease. */
    private void startDrain() {
        try { executor.execute(this::drain); }
        catch (RuntimeException error) {
            rememberFailure(error);
            SQLExecutors.CONTROL.execute(() -> { failWork(error); drain(); });
        }
    }
    /** Drains accepted work in order without holding the transaction monitor during JDBC or callbacks. */
    private void drain() {
        while (true) {
            Runnable task;
            synchronized (this) {
                task = queue.pollFirst();
                if (task == null) { draining = false; lastActivity = System.nanoTime(); return; }
            }
            task.run();
        }
    }
    /** Registers exactly one finalizer; an incompatible competing request never issues another JDBC call. */
    private void finish(boolean commit, Handler<AsyncResult<TransactionOutcome>> handler, boolean internal) {
        boolean start = false; Throwable rejected = null;
        synchronized (this) {
            if (managed && !internal) rejected = new IllegalStateException("Complete the withTransaction work Promise instead");
            else if (finalCommit != null && finalCommit != commit)
                rejected = new SQLTransactionException("finalization", outcome, new IllegalStateException("A different finalizer already owns this transaction"));
            else if (finalCommit == null && !terminal.get()) {
                finalCommit = commit; accepting = false;
                if (!commit) skipQueued = true;
                queue.addLast(this::finalizeConnection);
                if (!draining) { draining = true; start = true; }
            }
        }
        if (rejected != null) SQLExecutors.deliver(handler, Future.failedFuture(rejected));
        else {
            onComplete(handler);
            if (!commit) startWatchdog();
            if (start) startDrain();
        }
    }
    /** Records the original failure and requests rollback even if the application never completes its Promise. */
    private void failWork(Throwable error) {
        rememberFailure(error);
        synchronized (this) { if (terminal.get()) return; accepting = false; skipQueued = true; state = State.ROLLBACK_ONLY; }
        finish(false, ignored -> { }, true);
    }
    /** Preserves the first operational failure for final result reporting. */
    private synchronized void rememberFailure(Throwable error) { if (!terminal.get() && failure == null) failure = error; }
    /** Tracks the currently cancellable JDBC statement and configures its driver timeout. */
    private void observeStatement(Statement statement) {
        runningStatement = statement;
        if (statement != null && options.getStatementTimeoutMillis() > 0) {
            try { statement.setQueryTimeout((int) Math.min(Integer.MAX_VALUE,
                    Math.max(1, (options.getStatementTimeoutMillis() + 999) / 1000))); }
            catch (SQLException error) { throw new IllegalStateException("Cannot configure statement timeout", error); }
        }
    }
    /** Requests statement interruption from a separate executor and starts bounded cleanup. */
    private void cancelWith(Throwable error) {
        if (terminal.get()) return;
        rememberFailure(error); failWork(error); startWatchdog();
        Statement statement = runningStatement;
        if (statement != null) SQLExecutors.CONTROL.execute(() -> {
            try { statement.cancel(); } catch (Throwable cancelError) { SQLExecutors.report(cancelError); }
        });
    }
    /** Bounds blocked rollback, commit and cleanup without offering an active connection to another borrower. */
    private synchronized void startWatchdog() {
        if (watchdogStarted || terminal.get()) return;
        watchdogStarted = true;
        addTimer(SQLExecutors.TIMER.schedule(() -> SQLExecutors.CONTROL.execute(() -> {
            if (terminal.get()) return;
            pool.abortConnection(connection);
            TransactionOutcome known = acknowledgedOutcome;
            SQLTransactionException error = new SQLTransactionException("cleanup-timeout", known,
                    failure == null ? new TimeoutException("Transaction cleanup timed out") : failure);
            complete(known, error);
        }), options.getCleanupTimeoutMillis(), TimeUnit.MILLISECONDS));
    }
    /** Performs a single database finalizer and reset/discard, retaining uncertain commit outcomes. */
    private void finalizeConnection() {
        if (terminal.get()) return;
        boolean commit;
        synchronized (this) { commit = Boolean.TRUE.equals(finalCommit) && failure == null; state = commit ? State.COMMITTING : State.ROLLING_BACK; }
        startWatchdog();
        TransactionOutcome result = TransactionOutcome.UNKNOWN; Throwable error = failure; String phase = commit ? "commit" : "rollback";
        boolean discard = SQLConnectionPool.isConnectionFailure(error);
        try {
            if (commit) connection.commit(); else connection.rollback();
            result = commit ? TransactionOutcome.COMMITTED : TransactionOutcome.ROLLED_BACK;
            acknowledgedOutcome = result;
        } catch (Throwable databaseError) {
            discard = true;
            if (commit && databaseError instanceof SQLTransactionRollbackException) result = TransactionOutcome.ROLLED_BACK;
            if (error == null) error = databaseError; else error.addSuppressed(databaseError);
        }
        synchronized (this) { if (!terminal.get()) state = State.CLEANING; }
        try { pool.finishConnection(connection, discard, true); }
        catch (Throwable cleanupError) {
            if (error == null) { error = cleanupError; phase = "cleanup"; }
            else error.addSuppressed(cleanupError);
        }
        if (error != null && failure != null && result == TransactionOutcome.ROLLED_BACK) phase = "execute";
        complete(result, error == null ? null : new SQLTransactionException(phase, result, error));
    }
    /** Settles all listeners and pending operation callbacks at most once. */
    private void complete(TransactionOutcome result, Throwable error) {
        if (!terminal.compareAndSet(false, true)) return;
        List<Runnable> abandoned;
        synchronized (this) {
            outcome = result; state = State.CLOSED; accepting = false;
            timers.forEach(timer -> timer.cancel(false)); timers.clear();
            abandoned = new ArrayList<>(queue); queue.clear();
        }
        Throwable stopped = error == null ? new IllegalStateException("Transaction is closed") : error;
        for (Runnable task : abandoned) if (task instanceof SQLTransaction.Task<?> sqlTask) sqlTask.reply(Future.failedFuture(stopped));
        Task<?> current = runningTask;
        if (current != null) current.reply(Future.failedFuture(stopped));
        if (error == null) completion.tryComplete(result); else completion.tryFail(error);
    }
    /** Retains timer handles for cancellation at final completion. */
    private synchronized void addTimer(ScheduledFuture<?> timer) {
        if (terminal.get()) timer.cancel(false); else timers.add(timer);
    }
    /** Treats callback exceptions as a work failure before final completion, never as a second callback. */
    private <T> void deliverStep(Handler<AsyncResult<T>> handler, AsyncResult<T> result) {
        try { handler.handle(result); }
        catch (Throwable error) { if (terminal.get()) SQLExecutors.report(error); else failWork(error); }
    }
    /** Internal operation allowed to propagate JDBC and conversion failures. */
    @FunctionalInterface private interface SQLTask<T> {
        /** Executes only while this transaction owns its connection. */
        T run() throws Exception;
    }
    /** One queued operation with an independent exactly-once callback gate. */
    private final class Task<T> implements Runnable {
        final SQLTask<T> work; final Handler<AsyncResult<T>> handler; final AtomicBoolean replied = new AtomicBoolean();
        /** Records the operation and its result handler. */
        Task(SQLTask<T> work, Handler<AsyncResult<T>> handler) { this.work = work; this.handler = handler; }
        /** Executes or rejects queued work after rollback/cancellation. */
        @Override public void run() {
            if (terminal.get() || skipQueued) { reply(Future.failedFuture(failure == null
                    ? new CancellationException("Transaction rolled back before this operation") : failure)); return; }
            runningTask = this;
            ScheduledFuture<?> deadline = options.getStatementTimeoutMillis() == 0 ? null
                    : SQLExecutors.TIMER.schedule(() -> cancelWith(new TimeoutException("SQL statement timed out")),
                            options.getStatementTimeoutMillis(), TimeUnit.MILLISECONDS);
            AsyncResult<T> result;
            try { result = Future.succeededFuture(work.run()); }
            catch (Throwable error) { failWork(error); result = Future.failedFuture(error); }
            finally { if (deadline != null) deadline.cancel(false); runningStatement = null; }
            // Drivers may complete normally after cancellation; retain the transaction's recorded failure.
            Throwable stopped = failure;
            if (result.succeeded() && stopped != null) result = Future.failedFuture(stopped);
            reply(result); runningTask = null; lastActivity = System.nanoTime();
        }
        /** Delivers this operation once even when a timeout races the JDBC return. */
        void reply(AsyncResult<T> result) { if (replied.compareAndSet(false, true)) deliverStep(handler, result); }
    }
}
