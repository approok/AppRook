package com.approok.provider.integration;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.async.Promise;
import com.approok.provider.core.sql.*;
import com.approok.provider.core.sql.types.ExecutionStatus;
import com.mysql.cj.jdbc.exceptions.MySQLStatementCancelledException;

/**
 * Shared database-backed tests for connection ownership and transaction outcomes.
 * Each backend subclass selects a fixture. The harness opens the server or configured
 * connection and owns test tables and pool cleanup.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Execution(ExecutionMode.SAME_THREAD)
@Timeout(60)
abstract class TransactionContract {

    /** Creates a transaction contract with default field values. */
    TransactionContract() {
    }
    private SqlDatabase.RunningDatabase database;
    private Connection observer;
    private SQLProvider provider;
    private SQLConnectionPool pool;
    private final List<SQLTransaction> transactions = new CopyOnWriteArrayList<>();
    private String accounts;
    private String ledger;
    private boolean accountsCreated;
    private boolean ledgerCreated;

    /** {@return backend used for this test instance} */
    abstract SqlDatabase engine();

    /** {@return the active test database fixture} */
    final SqlDatabase.RunningDatabase database() { return database; }

    /** {@return whether to exercise Oracle pooled-connection ownership} */
    boolean oraclePooled() { return false; }

    /**
     * Prepares the backend, pool and provider for this fixture.
     * @throws Exception if the configured backend cannot start or initialize
     */
    @BeforeAll
    void startServer() throws Exception {
        database = engine().start();
        try (Connection connection = database.connect()) {
            DatabaseMetaData metadata = connection.getMetaData();
            assertEquals(engine().product, metadata.getDatabaseProductName());
            assertTrue(metadata.supportsTransactions(), "Server must support JDBC transactions");
            if (engine() == SqlDatabase.YUGABYTEDB || engine() == SqlDatabase.POSTGRESQL) {
                try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery("select version()")) {
                    assertTrue(rows.next());
                    boolean yugabyte = rows.getString(1).toLowerCase(Locale.ROOT).contains("yugabyte")
                            || rows.getString(1).contains("-YB-");
                    assertEquals(engine() == SqlDatabase.YUGABYTEDB, yugabyte, "Check the configured PostgreSQL/Yugabyte endpoint");
                }
            }
            System.out.println(getClass().getSimpleName() + ": " + metadata.getDatabaseProductName()
                    + " " + metadata.getDatabaseProductVersion() + "; " + metadata.getDriverName()
                    + " " + metadata.getDriverVersion());
        }
    }

    /**
     * Creates dedicated transaction fixtures for the next test case.
     * @throws Exception if creating the fixtures fails
     */
    @BeforeEach
    void createTables() throws Exception {
        transactions.clear();
        accountsCreated = false;
        ledgerCreated = false;
        String prefix = "wlt_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        accounts = prefix + "_a";
        ledger = prefix + "_l";
        observer = database.connect();
        observer.setAutoCommit(true);
        execute("create table " + accounts + " (id integer primary key, balance integer not null)" + engine().tableSuffix());
        accountsCreated = true;
        System.out.println(getClass().getSimpleName() + " created test table " + accounts);
        execute("create table " + ledger + " (id integer primary key, account_id integer not null, amount integer not null, "
                + "foreign key (account_id) references " + accounts + "(id))" + engine().tableSuffix());
        ledgerCreated = true;
        System.out.println(getClass().getSimpleName() + " created test table " + ledger);
        execute("insert into " + accounts + " (id, balance) values (1, 100)");
        execute("insert into " + accounts + " (id, balance) values (2, 0)");
        provider = database.provider(oraclePooled());
        pool = (SQLConnectionPool) provider.getConnectionPool();
    }

    /**
     * Removes this case's test tables and releases its pool resources.
     * @throws Exception if cleanup fails
     */
    @AfterEach
    void removeTables() throws Exception {
        List<Throwable> failures = new ArrayList<>();
        for (SQLTransaction transaction : transactions) {
            try { await(transaction::closeAsync); } catch (Throwable failure) { failures.add(failure); }
        }
        if (pool != null) {
            try { assertEquals(0, pool.getAllocatedConnectionCount(), "No leases may survive final completion"); }
            catch (Throwable failure) { failures.add(failure); }
            try { pool.close(); } catch (Throwable failure) { failures.add(failure); }
            pool = null;
        }
        if (observer != null) {
            try { if (ledgerCreated) dropTestTable(ledger); } catch (Throwable failure) { failures.add(failure); }
            try { if (accountsCreated) dropTestTable(accounts); } catch (Throwable failure) { failures.add(failure); }
            try { observer.close(); } catch (Throwable failure) { failures.add(failure); }
            observer = null;
        }
        if (!failures.isEmpty()) {
            AssertionError error = new AssertionError("Integration fixture cleanup failed");
            failures.forEach(error::addSuppressed);
            throw error;
        }
    }

    /** Stops the fixture-owned server, including when setup or a scenario failed. */
    @AfterAll
    void stopServer() { if (database != null) database.close(); }

    /**
     * Reads pending data on the same server session and exposes it to an observer only after commit.
     *
     * @throws Exception the operation reports an error
     */
    @Test
    void explicitCommitKeepsResultDependentQueriesOnOneSession() throws Exception {
        SQLTransaction transaction = begin();
        String session = session(transaction);
        long available = value(query(transaction, "select balance as amount from " + accounts + " where id=1"));
        long debit = available / 4;
        assertEquals(100, available);
        assertEquals(1, update(transaction, "update " + accounts + " set balance=balance-? where id=1",
                QueryParameter.create().addLong(debit)).getAffectedRowCount());
        long pending = value(query(transaction, "select balance as amount from " + accounts + " where id=1"));
        assertEquals(75, pending);
        update(transaction, "insert into " + ledger + " (id, account_id, amount) values (?, ?, ?)",
                QueryParameter.create().addInt(10).addInt(1).addLong(available - pending));
        assertEquals(session, session(transaction));
        assertUncommittedBalanceHidden();
        assertEquals(TransactionOutcome.COMMITTED, success(transaction::commit));
        assertEquals(TransactionOutcome.COMMITTED, success(transaction::commit));
        assertEquals(75, balance());
        assertEquals(25, scalar("select amount from " + ledger + " where id=10"));
        assertCleanPool();
    }

    /**
     * Chains asynchronous reads, dependent updates and a foreign-key batch before managed commit.
     *
     * @throws Exception the operation reports an error
     */
    @Test
    void managedCommitWaitsForDependentCallbacksAndBatch() throws Exception {
        Long remaining = success(handler -> provider.withTransaction(this::managedTransfer, handler));
        assertEquals(60, remaining);
        assertEquals(60, balance());
        assertEquals(2, ledgerRows());
        assertEquals(40, scalar("select sum(amount) from " + ledger));
        assertCleanPool();
    }

    /**
     * Rolls back an explicit scope even after queries observed its pending writes.
     *
     * @throws Exception the operation reports an error
     */
    @Test
    void explicitRollbackRemovesAllPendingWrites() throws Exception {
        SQLTransaction transaction = begin();
        update(transaction, "update " + accounts + " set balance=7 where id=1", null);
        assertEquals(7, value(query(transaction, "select balance as amount from " + accounts + " where id=1")));
        assertEquals(TransactionOutcome.ROLLED_BACK, success(transaction::rollback));
        assertEquals(TransactionOutcome.ROLLED_BACK, success(transaction::rollback));
        assertTrue(TransactionContract.<SQLUpdateResult>await(h -> transaction.executeUpdate(
                "update " + accounts + " set balance=8 where id=1", null, h)).failed());
        assertEquals(100, balance());
        assertCleanPool();
    }

    /**
     * Closing an unfinished explicit transaction is a rollback.
     *
     * @throws Exception the operation reports an error
     */
    @Test
    void closeRollsBackAnUnfinishedTransaction() throws Exception {
        SQLTransaction transaction = begin();
        update(transaction, "update " + accounts + " set balance=7 where id=1", null);
        assertEquals(TransactionOutcome.ROLLED_BACK, success(transaction::closeAsync));
        assertEquals(100, balance());
        assertCleanPool();
    }

    /**
     * A failed application Promise reports rollback after its earlier write has disappeared.
     *
     * @throws Exception the operation reports an error
     */
    @Test
    void managedBusinessFailureRollsBackBeforeOuterCallback() throws Exception {
        IllegalStateException business = new IllegalStateException("Reject transfer");
        AsyncResult<Object> result = await(handler -> provider.withTransaction((transaction, done) -> {
            transactions.add(transaction);
            transaction.executeUpdate("update " + accounts + " set balance=7 where id=1", null,
                    after(done, ignored -> done.tryFail(business)));
        }, handler));
        assertRolledBack(result);
        assertTrue(contains(result.cause(), error -> error == business));
        assertEquals(100, balance());
        assertCleanPool();
    }

    /**
     * Native duplicate-key errors roll back earlier DML and leave the pool usable.
     *
     * @throws Exception the operation reports an error
     */
    @Test
    void explicitSqlFailurePreservesNativeErrorAndRollsBack() throws Exception {
        SQLTransaction transaction = begin();
        update(transaction, "update " + accounts + " set balance=7 where id=1", null);
        AsyncResult<SQLUpdateResult> duplicate = await(handler -> transaction.executeUpdate(
                "insert into " + accounts + " (id, balance) values (1, 9)", null, handler));
        assertTrue(duplicate.failed());
        assertNativeDuplicate(duplicate.cause());
        assertRolledBack(await(transaction::onComplete));
        assertEquals(100, balance());
        assertCleanPool();
        assertRecoveryCommit();
    }

    /**
     * Completing a managed Promise cannot commit a transaction whose SQL step has failed.
     *
     * @throws Exception the operation reports an error
     */
    @Test
    void managedSqlFailureCannotBeOverriddenByPromiseSuccess() throws Exception {
        AsyncResult<Object> result = await(handler -> provider.withTransaction((transaction, done) -> {
            transactions.add(transaction);
            transaction.executeUpdate("update " + accounts + " set balance=7 where id=1", null, after(done, ignored ->
                transaction.executeUpdate("insert into " + accounts + " (id, balance) values (1, 9)", null,
                        duplicate -> done.tryComplete("Application attempted to ignore SQL failure"))));
        }, handler));
        assertRolledBack(result);
        assertNativeDuplicate(result.cause());
        assertEquals(100, balance());
        assertCleanPool();
    }

    /**
     * A duplicate after successful batch chunks rolls back every chunk and preceding DML.
     *
     * @param chunkSize chunk size in bytes
     * @throws Exception the operation reports an error
     */
    @ParameterizedTest(name = "batch error, chunk size {0}")
    @ValueSource(ints = {-1, 1, 2})
    void failedBatchRollsBackCompletedChunks(int chunkSize) throws Exception {
        SQLTransaction transaction = begin();
        update(transaction, "update " + accounts + " set balance=7 where id=1", null);
        AsyncResult<SQLBatchResult> result = await(handler -> transaction.executeBatch(ledgerInsert(),
                List.of(ledgerRow(10, 1, 10), ledgerRow(11, 1, 20), ledgerRow(10, 2, 30), ledgerRow(12, 2, 40)),
                chunkSize, handler));
        assertTrue(result.failed());
        assertNativeDuplicate(result.cause());
        assertRolledBack(await(transaction::onComplete));
        assertEquals(100, balance());
        assertEquals(0, ledgerRows());
        assertCleanPool();
        assertRecoveryCommit();
    }

    /**
     * A successful chunked batch remains pending until the owner explicitly commits or rolls back.
     *
     * @param chunkSize chunk size in bytes
     * @throws Exception the operation reports an error
     */
    @ParameterizedTest(name = "batch rollback, chunk size {0}")
    @ValueSource(ints = {-1, 2})
    void successfulBatchDoesNotCommitItself(int chunkSize) throws Exception {
        SQLTransaction transaction = begin();
        SQLBatchResult result = success(handler -> transaction.executeBatch(ledgerInsert(),
                List.of(ledgerRow(10, 1, 10), ledgerRow(11, 1, 20), ledgerRow(12, 2, 30)), chunkSize, handler));
        assertEquals(3, result.getUpdateCounts().length);
        for (long count : result.getUpdateCounts()) assertTrue(count >= 0 || count == Statement.SUCCESS_NO_INFO);
        assertEquals(3, value(query(transaction, "select count(*) as amount from " + ledger)));
        assertEquals(TransactionOutcome.ROLLED_BACK, success(transaction::rollback));
        assertEquals(0, ledgerRows());
        assertCleanPool();
    }

    /**
     * A short parameter row cannot inherit stale values from the preceding batch row.
     *
     * @throws Exception the operation reports an error
     */
    @Test
    void missingBatchParametersFailAndRollBack() throws Exception {
        SQLTransaction transaction = begin();
        AsyncResult<SQLBatchResult> result = await(handler -> transaction.executeBatch(ledgerInsert(),
                List.of(ledgerRow(10, 1, 10), QueryParameter.create().addInt(11)), 1, handler));
        assertTrue(result.failed(), "Driver must reject a row with missing bound parameters");
        assertRolledBack(await(transaction::onComplete));
        assertEquals(0, ledgerRows());
        assertCleanPool();
    }

    /**
     * The deadline fails a locked update; releasing our own blocker also permits drivers with delayed cancellation to roll back.
     *
     * @throws Exception the operation reports an error
     */
    @Test
    void statementTimeoutRollsBackWhileAnotherSessionHoldsARowLock() throws Exception {
        provider.setTransactionOptions(provider.getTransactionOptions().setStatementTimeoutMillis(1_000)
                .setCleanupTimeoutMillis(20_000));
        ScheduledExecutorService unlocker = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "wilabs-test-lock-release"); thread.setDaemon(true); return thread;
        });
        Future<?> unlock = null;
        observer.setAutoCommit(false);
        try {
            execute("update " + accounts + " set balance=1 where id=2");
            SQLTransaction transaction = begin();
            update(transaction, "update " + accounts + " set balance=7 where id=1", null);
            // Keep the lock beyond the deadline, but never depend on native cancellation to release our own test lock.
            unlock = unlocker.schedule(() -> {
                try { observer.rollback(); } catch (SQLException error) { throw new CompletionException(error); }
            }, 2, TimeUnit.SECONDS);
            AsyncResult<SQLUpdateResult> result = await(handler -> transaction.executeUpdate(
                    "update " + accounts + " set balance=8 where id=2", null, handler));
            assertTrue(result.failed(), "A statement waiting on a native row lock must time out");
            if (!contains(result.cause(), failure -> isStatementTimeout(engine(), failure))) {
                throw new AssertionError("The deadline or native cancellation cause must survive", result.cause());
            }
            assertRolledBack(await(transaction::onComplete));
        } finally {
            try { if (unlock != null) unlock.get(15, TimeUnit.SECONDS); }
            finally {
                unlocker.shutdownNow();
                observer.rollback();
                observer.setAutoCommit(true);
            }
        }
        assertEquals(100, balance());
        assertEquals(0, scalar("select balance from " + accounts + " where id=2"));
        assertCleanPool();
        assertRecoveryCommit();
    }

    /**
     * Rollback-only prevents explicit commit and retains the application cause.
     *
     * @throws Exception the operation reports an error
     */
    @Test
    void rollbackOnlyPreventsCommit() throws Exception {
        SQLTransaction transaction = begin();
        update(transaction, "update " + accounts + " set balance=7 where id=1", null);
        IllegalArgumentException rejected = new IllegalArgumentException("Transfer rejected");
        transaction.setRollbackOnly(rejected);
        assertRolledBack(await(transaction::onComplete));
        assertTrue(TransactionContract.<TransactionOutcome>await(transaction::commit).failed());
        assertEquals(100, balance());
        assertCleanPool();
    }

    /**
     * Returning a manual lease rolls it back, restores settings and invalidates the old handle.
     *
     * @throws Exception the operation reports an error
     */
    @Test
    void rawPoolReleaseRollsBackAndRestoresTheConnection() throws Exception {
        Connection first = success(handler -> pool.getConnection(false, handler));
        int isolation = first.getTransactionIsolation();
        String session;
        try {
            first.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
            session = jdbcSession(first);
            try (Statement statement = first.createStatement()) {
                statement.executeUpdate("update " + accounts + " set balance=7 where id=1");
            }
        } finally { pool.releaseConnection(first); }
        assertEquals(100, balance());
        assertThrows(SQLException.class, first::createStatement);
        Connection second = success(pool::getConnection);
        try {
            assertNotSame(first, second);
            assertEquals(session, jdbcSession(second), "A healthy physical session should be reused");
            assertTrue(second.getAutoCommit());
            assertEquals(isolation, second.getTransactionIsolation());
            pool.releaseConnection(first);
            assertEquals(1, pool.getAllocatedConnectionCount(), "Stale release must not return a newer lease");
        } finally { pool.releaseConnection(second); }
        assertCleanPool();
    }

    /**
     * The existing standalone batch API commits its single -1 chunk before returning success.
     *
     * @throws Exception the operation reports an error
     */
    @Test
    void standaloneMinusOneBatchCommitsBeforeReportingSuccess() throws Exception {
        List<SQLOperationResult> results = success(handler -> provider.executeBatchStatement(ledgerInsert(),
                List.of(ledgerRow(10, 1, 10), ledgerRow(11, 2, 20)), -1, handler));
        assertEquals(ExecutionStatus.SUCCESS, results.getLast().getExecutionStatus());
        assertEquals(2, ledgerRows());
        assertCleanPool();
    }

    /**
     * A partial driver batch failure cannot leave an earlier row committed through pool cleanup.
     *
     * @throws Exception the operation reports an error
     */
    @Test
    void standaloneMinusOneBatchFailureRollsBackPartialWork() throws Exception {
        AsyncResult<List<SQLOperationResult>> result = await(handler -> provider.executeBatchStatement(ledgerInsert(),
                List.of(ledgerRow(10, 1, 10), ledgerRow(10, 2, 20)), -1, handler));
        assertTrue(result.failed());
        assertNativeDuplicate(result.cause());
        assertEquals(0, ledgerRows());
        assertCleanPool();
    }

    /**
     * Continue-on-error discards a failed chunk, commits the next one and keeps the summary failed.
     *
     * @throws Exception the operation reports an error
     */
    @Test
    void standaloneContinueOnErrorDoesNotCommitTheFailedChunk() throws Exception {
        List<SQLOperationResult> results = success(handler -> provider.executeBatchStatement(ledgerInsert(),
                List.of(ledgerRow(10, 1, 10), ledgerRow(10, 2, 20), ledgerRow(11, 1, 30), ledgerRow(12, 2, 40)),
                2, true, handler));
        assertEquals(3, results.size());
        assertEquals(ExecutionStatus.FAIL, results.get(0).getExecutionStatus());
        assertNativeDuplicate(results.get(0).getCause());
        assertEquals(ExecutionStatus.SUCCESS, results.get(1).getExecutionStatus());
        assertEquals(ExecutionStatus.FAIL, results.getLast().getExecutionStatus());
        assertEquals(2, ledgerRows());
        assertEquals(0, scalar("select count(*) from " + ledger + " where id=10"));
        assertEquals(70, scalar("select sum(amount) from " + ledger));
        assertCleanPool();
    }

    /** Runs dependent work entirely through callbacks, as callers use withTransaction in production. */
    private void managedTransfer(SQLTransaction transaction, Promise<Long> done) {
        transactions.add(transaction);
        transaction.executeQuery(engine().sessionSql, after(done, firstSession -> {
            String session = firstSession.toJsonArray().getFirst().getString("sid");
            transaction.executeQuery("select balance as amount from " + accounts + " where id=1", after(done, before -> {
                long debit = value(before) * 2 / 5;
                transaction.executeUpdate("update " + accounts + " set balance=balance-? where id=1",
                        QueryParameter.create().addLong(debit), after(done, updated -> {
                    assertEquals(1, updated.getAffectedRowCount());
                    transaction.executeQuery("select balance as amount from " + accounts + " where id=1", after(done, pending -> {
                        long remaining = value(pending);
                        assertEquals(60, remaining);
                        transaction.executeBatch(ledgerInsert(), List.of(ledgerRow(10, 1, (int) debit / 2),
                                ledgerRow(11, 2, (int) debit / 2)), 1, after(done, batch ->
                            transaction.executeQuery(engine().sessionSql, after(done, lastSession -> {
                                assertEquals(session, lastSession.toJsonArray().getFirst().getString("sid"));
                                done.tryComplete(remaining);
                            }))));
                    }));
                }));
            }));
        }));
    }

    /** Forwards failures and catches callback assertions so an asynchronous scope cannot hang. */
    private static <T> Handler<AsyncResult<T>> after(Promise<?> done, Consumer<T> next) {
        return result -> {
            if (result.failed()) { done.tryFail(result.cause()); return; }
            try { next.accept(result.result()); } catch (Throwable failure) { done.tryFail(failure); }
        };
    }

    /** Starts and remembers an explicit scope for deterministic cleanup after test failures. */
    private SQLTransaction begin() throws Exception {
        SQLTransaction transaction = success(provider::beginTransaction);
        transactions.add(transaction);
        return transaction;
    }

    /** Runs a query through the transaction and returns detached rows. */
    private QueryResult query(SQLTransaction transaction, String sql) throws Exception {
        return success(handler -> transaction.executeQuery(sql, handler));
    }

    /** Runs a parameterized update through the transaction. */
    private SQLUpdateResult update(SQLTransaction transaction, String sql, QueryParameter parameters) throws Exception {
        return success(handler -> transaction.executeUpdate(sql, parameters, handler));
    }

    /** Reads the native session identifier through the transaction API. */
    private String session(SQLTransaction transaction) throws Exception {
        return query(transaction, engine().sessionSql).toJsonArray().getFirst().getString("sid");
    }

    /** Reads the native session identifier from a raw lease without unwrapping it. */
    private String jdbcSession(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(engine().sessionSql)) {
            assertTrue(rows.next());
            return rows.getString(1);
        }
    }

    /** Extracts a numeric result consistently across Oracle NUMBER and the other JDBC integer types. */
    private static long value(QueryResult result) { return result.toJsonArray().getFirst().getLong("amount"); }

    /** Returns the test-owned ledger insert with typed parameters. */
    private String ledgerInsert() { return "insert into " + ledger + " (id, account_id, amount) values (?, ?, ?)"; }

    /** Binds a complete ledger row; incomplete rows are created explicitly by the error test. */
    private static QueryParameter ledgerRow(int id, int account, int amount) {
        return QueryParameter.create().addInt(id).addInt(account).addInt(amount);
    }

    /** Executes fixture DDL or seed data on the independent auto-commit connection. */
    private void execute(String sql) throws SQLException {
        try (Statement statement = observer.createStatement()) { statement.executeUpdate(sql); }
    }

    /** Drops only a table created by this fixture; Oracle PURGE avoids leaving recycle-bin objects. */
    private void dropTestTable(String table) throws SQLException {
        boolean owned = accountsCreated && table.equals(accounts) || ledgerCreated && table.equals(ledger);
        if (!owned || !table.matches("wlt_[0-9a-f]{12}_[al]")) {
            throw new IllegalArgumentException("Refusing to drop a table not owned by this test");
        }
        execute("drop table " + table + (engine() == SqlDatabase.ORACLE ? " purge" : ""));
        if (table.equals(accounts)) accountsCreated = false;
        if (table.equals(ledger)) ledgerCreated = false;
        System.out.println(getClass().getSimpleName() + " dropped test table " + table);
    }

    /** Reads committed data from an independent connection with a bounded JDBC query timeout. */
    private long scalar(String sql) throws SQLException {
        try (Statement statement = observer.createStatement()) {
            statement.setQueryTimeout(10);
            try (ResultSet rows = statement.executeQuery(sql)) { assertTrue(rows.next()); return rows.getLong(1); }
        }
    }

    /** Returns the committed account balance. */
    private long balance() throws SQLException { return scalar("select balance from " + accounts + " where id=1"); }

    /** Returns the committed ledger count. */
    private long ledgerRows() throws SQLException { return scalar("select count(*) from " + ledger); }

    /** Accepts SQL Server read locks or an old committed version, and rejects dirty-read visibility. */
    private void assertUncommittedBalanceHidden() throws SQLException {
        if (engine() != SqlDatabase.MSSQL) { assertEquals(100, balance()); return; }
        execute("set lock_timeout 500");
        try { assertEquals(100, balance()); }
        catch (SQLException locked) { assertEquals(1222, locked.getErrorCode(), "Only SQL Server's read lock timeout is expected"); }
        finally { execute("set lock_timeout -1"); }
    }

    /** Verifies both final resource accounting and a fresh auto-commit checkout. */
    private void assertCleanPool() throws Exception {
        assertEquals(0, pool.getAllocatedConnectionCount());
        assertEquals(1, pool.getAvailableConnections().size());
        Connection connection = success(pool::getConnection);
        try { assertTrue(connection.getAutoCommit()); }
        finally { pool.releaseConnection(connection); }
        assertEquals(0, pool.getAllocatedConnectionCount());
    }

    /** Proves a server error did not poison the next transaction borrowed from the pool. */
    private void assertRecoveryCommit() throws Exception {
        SQLTransaction recovery = begin();
        update(recovery, "update " + accounts + " set balance=99 where id=1", null);
        assertEquals(TransactionOutcome.COMMITTED, success(recovery::commit));
        assertEquals(99, balance());
        assertCleanPool();
    }

    /** Requires a failed final result with a confirmed database rollback outcome. */
    private static void assertRolledBack(AsyncResult<?> result) {
        assertTrue(result.failed());
        SQLTransactionException failure = assertInstanceOf(SQLTransactionException.class, result.cause());
        assertEquals(TransactionOutcome.ROLLED_BACK, failure.getOutcome());
    }

    /** Checks SQLState/vendor code even when a driver wraps its server error in a batch exception. */
    private void assertNativeDuplicate(Throwable failure) {
        assertTrue(contains(failure, error -> error instanceof SQLException sql && engine().isDuplicateKey(sql)),
                () -> "Native duplicate-key SQLState/vendor code was lost: " + failure);
    }

    /** Recognizes provider deadlines and vendor cancellation errors without accepting unrelated SQL failures. */
    static boolean isStatementTimeout(SqlDatabase engine, Throwable failure) {
        if (failure instanceof TimeoutException || failure instanceof SQLTimeoutException) return true;
        if (!(failure instanceof SQLException sql)) return false;
        // Connector/J can report Statement.cancel() with a dedicated exception and no SQLState.
        return engine == SqlDatabase.MYSQL && sql instanceof MySQLStatementCancelledException
                || Set.of("57014", "70100", "HY008", "HYT00", "HYT01", "S1T00").contains(String.valueOf(sql.getSQLState()))
                || engine == SqlDatabase.ORACLE && sql.getErrorCode() == 1013;
    }

    /**
     * Searches JDBC next exceptions, causes, and suppressed failures without visiting the same
     * exception twice.
     *
     * @param failure the starting failure
     * @param predicate the match to look for
     * @return whether any reachable failure matched
     */
    static boolean contains(Throwable failure, java.util.function.Predicate<Throwable> predicate) {
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<Throwable> pending = new ArrayDeque<>();
        pending.add(failure);
        while (!pending.isEmpty()) {
            Throwable current = pending.removeFirst();
            if (!visited.add(current)) continue;
            if (predicate.test(current)) return true;
            if (current.getCause() != null) pending.add(current.getCause());
            if (current instanceof SQLException sql && sql.getNextException() != null) pending.add(sql.getNextException());
            pending.addAll(Arrays.asList(current.getSuppressed()));
        }
        return false;
    }

    /**
     * Waits up to 30 seconds for the callback and preserves failure outcomes for assertions.
     *
     * @param <T> the callback's success value type
     * @param start the operation to start with the completion callback
     * @return the callback outcome
     * @throws Exception if waiting is interrupted, fails, or times out
     */
    static <T> AsyncResult<T> await(Consumer<Handler<AsyncResult<T>>> start) throws Exception {
        CompletableFuture<AsyncResult<T>> result = new CompletableFuture<>();
        start.accept(result::complete);
        return result.get(30, TimeUnit.SECONDS);
    }

    /**
     * Waits for the callback, asserts success, and unwraps the value.
     *
     * @param <T> the callback's success value type
     * @param start the operation to start with the completion callback
     * @return the value carried by the callback
     * @throws Exception if waiting is interrupted, fails, or times out
     */
    static <T> T success(Consumer<Handler<AsyncResult<T>>> start) throws Exception {
        AsyncResult<T> result = await(start);
        assertTrue(result.succeeded(), () -> String.valueOf(result.cause()));
        return result.result();
    }
}
