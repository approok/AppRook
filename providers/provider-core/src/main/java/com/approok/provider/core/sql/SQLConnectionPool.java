package com.approok.provider.core.sql;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import com.approok.core.Context;
import com.approok.core.WiRetry;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;

/**
 * Manages physical JDBC connections and exclusive checkout handles. Return a raw
 * checkout promptly so tracked statements can close and session state can be reset.
 * Closing the pool ends future availability of its connections.
 */
public abstract class SQLConnectionPool extends AbstractConnectionPool<Connection> implements AutoCloseable {
    private SQLConnectionOptions sqlConnectionOptions;
    private final Map<Connection, Entry> entries = new IdentityHashMap<>();
    private final Map<Connection, Lease> leases = new IdentityHashMap<>();
    private final Deque<Entry> available = new ArrayDeque<>();
    private int creating;
    private int sequence;
    private boolean closed;
    private int validationTimeoutSeconds = 5;
    private volatile Supplier<CheckoutLifecycle> checkoutLifecycle;
    /** Diagnostic compatibility view; never used as the ownership registry. */
    protected final ConcurrentHashMap<Integer, Connection> mAllocatedConnections = new ConcurrentHashMap<>();
    /** Diagnostic compatibility view containing inactive checkout handles. */
    protected final ConcurrentHashMap<Integer, Connection> mAvailableConnections = new ConcurrentHashMap<>();

    /**
     * Creates an empty pool with the common default capacity.
     *
     * @param context hosting AppRook context
     */
    public SQLConnectionPool(Context context) { setContext(context); }

    /**
     * Configures a pool; call initConnections explicitly or use the provider builder to prefill it.
     *
     * @param context hosting AppRook context
     * @param options options for this operation
     * @param size size for this operation
     * @param preInitialize whether pre initialize is enabled
     */
    public SQLConnectionPool(Context context, SQLConnectionOptions options, int size, boolean preInitialize) {
        this(context); setSqlConnectionOptions(options); setPoolSize(size); setPreInitialize(preInitialize);
    }

    /**
     * Also configures legacy acquisition retries and their delay in milliseconds.
     *
     * @param context hosting AppRook context
     * @param options options for this operation
     * @param size size for this operation
     * @param preInitialize whether pre initialize is enabled
     * @param retriesCount number of retry attempts
     * @param retriesDelay delay between retry attempts in milliseconds
     */
    public SQLConnectionPool(Context context, SQLConnectionOptions options, int size, boolean preInitialize,
            int retriesCount, int retriesDelay) {
        this(context, options, size, preInitialize); setRetriesCount(retriesCount); setRetriesDelay(retriesDelay);
    }

    /**
     * Optional per-checkout scope for standalone provider operations and raw getConnection calls.
     * Capture runs on the caller thread before submission. Supplying a scope may reject admission
     * by throwing a RuntimeException. Pass null to disable tracking for future checkouts.
     * Native prefill, explicit transactions, cursors and arrays do not use this hook.
     *
     * @param lifecycle supplier called when a value is needed
     */
    public void setCheckoutLifecycle(Supplier<CheckoutLifecycle> lifecycle) { checkoutLifecycle = lifecycle; }

    /**
     * Scope captured for a single pool checkout. Implementations restore caller context while the
     * result callback runs and release scope resources once callback and checkout cleanup finish.
     */
    public interface CheckoutLifecycle {
        /**
         * Invokes the result callback exactly once and synchronously in the captured scope.
         *
         * @param callback result delivery to invoke
         */
        void inScope(Runnable callback);

        /**
         * Runs once after the result callback and native checkout work have ended.
         *
         * @param cleanupFailure failure from checkout cleanup, or {@code null} if no failure was reported
         */
        void completed(Throwable cleanupFailure);
    }

    private Checkout captureCheckout() {
        Supplier<CheckoutLifecycle> factory = checkoutLifecycle;
        return factory == null ? Checkout.UNTRACKED : new Checkout(Objects.requireNonNull(factory.get()));
    }

    /**
     * Borrows synchronously and applies the requested auto-commit mode. Callers own all JDBC
     * work until release/close. Callback exceptions propagate and never trigger a second result.
     */
    @Override public void getConnection(boolean autoCommit, Handler<AsyncResult<Connection>> handler) {
        Checkout checkout;
        try { checkout = captureCheckout(); }
        catch (RuntimeException rejected) { handler.handle(Future.failedFuture(rejected)); return; }
        AsyncResult<Connection> result = tryAcquireConnection(autoCommit, false, checkout);
        if (result != null) { checkout.reply(handler, result); return; }
        if (getRetriesCount() <= 0 || getContext() == null) {
            checkout.reply(handler, Future.failedFuture("Maximum pool size reached, no available connections!")); return;
        }
        AtomicBoolean completed = new AtomicBoolean();
        try {
            getContext().retry(new WiRetry<AsyncResult<Connection>>() {
                @Override public void run() {
                    if (!checkout.startWork(completed)) return;
                    try {
                        AsyncResult<Connection> acquired = tryAcquireConnection(autoCommit, false, checkout);
                        if (acquired != null) complete(acquired);
                    } finally { checkout.endWork(null); }
                }
            }, resultHandler -> {
                if (completed.compareAndSet(false, true)) checkout.reply(handler, resultHandler.succeeded()
                        ? resultHandler.result() : Future.failedFuture("Maximum pool size reached, no available connections!"));
                else if (checkout != Checkout.UNTRACKED && resultHandler.succeeded() && resultHandler.result().succeeded())
                    releaseConnection(resultHandler.result().result());
            }, getRetriesCount(), getRetriesDelay());
        } catch (RuntimeException rejected) {
            if (checkout == Checkout.UNTRACKED || !completed.compareAndSet(false, true)) throw rejected;
            checkout.reply(handler, Future.failedFuture(rejected));
        }
    }

    /** Borrows a distinct checkout handle with autoCommit=true. */
    @Override public void getConnection(Handler<AsyncResult<Connection>> handler) { getConnection(true, handler); }

    /**
     * Acquires on the supplied JDBC executor, including every retry. Timeout can complete before
     * a slow driver returns; a connection obtained after timeout is released without delivery.
     */
    void acquireAsync(boolean autoCommit, Executor executor, long timeoutMillis, int retries,
            Handler<AsyncResult<Connection>> handler) {
        acquireAsync(autoCommit, executor, timeoutMillis, retries, Checkout.UNTRACKED, handler);
    }

    /**
     * Queues a native tracked checkout for standalone execution or an asynchronous raw adapter.
     *
     * @param autoCommit automatic commit setting
     * @param executor executor for this operation
     * @param timeoutMillis timeout in milliseconds
     * @param retries retries for this operation
     * @param handler callback that receives the connection result or a reported failure
     */
    protected final void acquireTrackedAsync(boolean autoCommit, Executor executor, long timeoutMillis, int retries,
            Handler<AsyncResult<Connection>> handler) {
        Checkout checkout;
        try { checkout = captureCheckout(); }
        catch (RuntimeException rejected) { SQLExecutors.deliver(handler, Future.failedFuture(rejected)); return; }
        acquireAsync(autoCommit, executor, timeoutMillis, retries, checkout, handler);
    }

    private void acquireAsync(boolean autoCommit, Executor executor, long timeoutMillis, int retries,
            Checkout checkout, Handler<AsyncResult<Connection>> handler) {
        Handler<AsyncResult<Connection>> scoped = checkout == Checkout.UNTRACKED
                ? handler : result -> checkout.reply(handler, result);
        AtomicBoolean completed = new AtomicBoolean();
        var timer = SQLExecutors.TIMER.schedule(() -> {
            if (completed.compareAndSet(false, true)) SQLExecutors.CONTROL.execute(() -> SQLExecutors.deliver(scoped,
                    Future.failedFuture(new java.util.concurrent.TimeoutException("SQL connection acquisition timed out"))));
        }, timeoutMillis, TimeUnit.MILLISECONDS);
        /**
         * One acquisition attempt. It acquires a connection on the supplied JDBC executor and uses
         * the control scheduler to retry when capacity is exhausted.
         */
        class Attempt implements Runnable {
            private int remaining = retries;
            /** Submits one acquisition attempt without blocking the scheduler thread. */
            void submit() {
                if (completed.get()) return;
                try { executor.execute(this); }
                catch (RuntimeException failure) { finish(Future.failedFuture(failure)); }
            }
            /** Reserves or creates outside event loops and waits only when capacity is exhausted. */
            @Override public void run() {
                if (!checkout.startWork(completed)) return;
                try {
                    AsyncResult<Connection> acquired = tryAcquireConnection(autoCommit, false, checkout);
                    if (acquired != null) { finish(acquired); return; }
                    if (remaining-- > 0 && !completed.get()) SQLExecutors.TIMER.schedule(this::submit,
                            Math.max(10, getRetriesDelay()), TimeUnit.MILLISECONDS);
                    else finish(Future.failedFuture("Maximum pool size reached, no available connections!"));
                } finally { checkout.endWork(null); }
            }
            /** Chooses a single result and safely returns a lease that arrives too late. */
            void finish(AsyncResult<Connection> acquired) {
                if (completed.compareAndSet(false, true)) {
                    timer.cancel(false); SQLExecutors.deliver(scoped, acquired);
                } else if (acquired.succeeded()) releaseConnection(acquired.result());
            }
        }
        new Attempt().submit();
    }

    /** Reserves capacity under the monitor, then does all network and driver work outside it. */
    private AsyncResult<Connection> tryAcquireConnection(boolean autoCommit, boolean newOnly, Checkout checkout) {
        Entry entry;
        synchronized (this) {
            if (closed) return Future.failedFuture("SQL connection pool is closed");
            if (getPoolSize() <= 0) return Future.failedFuture("SQL pool size must be positive");
            entry = newOnly ? null : available.pollFirst();
            if (entry != null) mAvailableConnections.remove(entry.id);
            else if (entries.size() + creating < getPoolSize()) creating++;
            else return null;
        }
        boolean reservedCreation = entry == null;
        try {
            if (entry != null && (entry.connection.isClosed()
                    || !validateConnection(entry.connection) || !isUsable(entry.connection))) {
                synchronized (this) { removeEntry(entry); creating++; }
                reservedCreation = true;
                Connection invalid = entry.connection; entry = null;
                try { closePhysicalConnection(invalid); }
                catch (Throwable cleanup) {
                    checkout.cleanupFailed(cleanup);
                    if (!(cleanup instanceof SQLException)) throw cleanup;
                    // Continue replacing the discarded connection after a JDBC close failure.
                    SQLExecutors.report(cleanup);
                }
            }
            if (entry == null) {
                Connection connection = Objects.requireNonNull(createConnection(), "Driver returned a null connection");
                try { entry = new Entry(connection, new Baseline(connection)); }
                catch (Throwable failure) {
                    try { closePhysicalConnection(connection); } catch (Throwable cleanup) { checkout.cleanupFailed(cleanup); failure.addSuppressed(cleanup); }
                    throw failure;
                }
                synchronized (this) { entry.id = ++sequence; entries.put(connection, entry); creating--; }
                reservedCreation = false;
            }
            configureAutoCommit(entry.connection, autoCommit);
            Lease lease = new Lease(entry, checkout);
            synchronized (this) {
                if (closed) throw new SQLException("SQL connection pool is closed");
                checkout.retainWork();
                leases.put(lease.handle, lease); mAllocatedConnections.put(entry.id, lease.handle);
            }
            return Future.succeededFuture(lease.handle);
        } catch (Throwable failure) {
            if (reservedCreation) synchronized (this) { creating--; }
            if (entry != null) {
                removeEntry(entry);
                try { closePhysicalConnection(entry.connection); } catch (Throwable cleanup) { checkout.cleanupFailed(cleanup); failure.addSuppressed(cleanup); }
            }
            return Future.failedFuture(failure);
        }
    }

    /** Validates an open connection before it is borrowed again. */
    protected boolean validateConnection(Connection connection) throws SQLException {
        return connection.isValid(validationTimeoutSeconds);
    }

    /** Applies the requested commit mode before delivering a connection. */
    protected void configureAutoCommit(Connection connection, boolean autoCommit) throws SQLException {
        connection.setAutoCommit(autoCommit);
    }

    /** Fills available capacity without leaving connections allocated to a nonexistent borrower. */
    @Override public void initConnections() {
        while (true) {
            AsyncResult<Connection> result = tryAcquireConnection(true, true, Checkout.UNTRACKED);
            if (result == null) return;
            if (result.failed()) throw new IllegalStateException("Cannot initialize SQL pool", result.cause());
            try { finishConnection(result.result(), false, false); }
            catch (SQLException failure) { throw new IllegalStateException("Cannot initialize SQL pool", failure); }
        }
    }

    /**
     * Returns a checkout, closes tracked resources and restores the session baseline.
     * Duplicate, stale and foreign handles are ignored. Cleanup failures are logged.
     * @param connection handle issued by this pool
     */
    public void releaseConnection(Connection connection) {
        try { finishConnection(connection, false, false); }
        catch (SQLException failure) { SQLExecutors.report(failure); }
    }

    /**
     * Discards a broken checkout in place of returning it for reuse.
     * @param connection handle issued by this pool
     */
    public void discardConnection(Connection connection) {
        try { finishConnection(connection, true, true); }
        catch (SQLException failure) { SQLExecutors.report(failure); }
    }

    /** Returns a finalized lease, propagating cleanup errors to the transaction owner. */
    void finishConnection(Connection handle, boolean discard, boolean resolved) throws SQLException {
        finishConnection(handle, discard, resolved, null);
    }

    /** Includes a failed session cleanup in the checkout result and keeps that session out of the pool. */
    void finishConnection(Connection handle, boolean discard, boolean resolved, Throwable cleanupFailure) throws SQLException {
        Lease lease;
        synchronized (this) {
            lease = leases.remove(handle);
            if (lease == null) return;
            lease.released = true;
            mAllocatedConnections.remove(lease.entry.id);
        }
        boolean requestedDiscard = discard;
        Throwable failure = cleanupFailure;
        if (failure != null) discard = true;
        try { lease.closeResources(); } catch (Throwable error) {
            if (failure == null) failure = error;
            else if (failure != error) failure.addSuppressed(error);
            discard = true;
        }
        try {
            if (!requestedDiscard && !lease.entry.connection.isClosed()) {
                // Resource close failure must not skip rollback of unfinished writes.
                if (!resolved && !lease.entry.connection.getAutoCommit()) lease.entry.connection.rollback();
                if (!discard) lease.entry.baseline.restore(lease.entry.connection,
                        lease.sessionStateChanged || lease.entry.exposed);
            } else discard = true;
        } catch (Throwable error) {
            if (failure == null) failure = error; else failure.addSuppressed(error);
            discard = true;
        }
        synchronized (this) {
            if (closed || lease.entry.invalid) discard = true;
            lease.ended = true;
            if (!discard) {
                available.addLast(lease.entry); mAvailableConnections.put(lease.entry.id, handle);
            } else entries.remove(lease.entry.connection);
        }
        if (discard) {
            try { closePhysicalConnection(lease.entry.connection); }
            catch (Throwable error) { if (failure == null) failure = error; else failure.addSuppressed(error); }
        }
        lease.checkout.endWork(failure);
        if (failure != null) throw failure instanceof SQLException sql ? sql : new SQLException("Connection cleanup failed", failure);
    }

    /** Removes a physical entry that failed validation, keeping its capacity reserved for replacement. */
    private synchronized void removeEntry(Entry entry) {
        entries.remove(entry.connection); available.remove(entry); mAvailableConnections.remove(entry.id);
    }

    /**
     * Opens a new physical JDBC connection for the pool.
     * @return new connection with driver defaults
     * @throws ClassNotFoundException if the JDBC driver is unavailable
     * @throws SQLException if the database connection fails
     */
    public abstract Connection createConnection() throws ClassNotFoundException, SQLException;

    /** Quarantines a timed-out lease immediately; abort and physical close run outside the timer. */
    void abortConnection(Connection handle) {
        Lease lease;
        synchronized (this) {
            lease = leases.remove(handle);
            if (lease == null && Proxy.isProxyClass(handle.getClass())
                    && Proxy.getInvocationHandler(handle) instanceof SQLConnectionPool.Lease owned && !owned.ended) lease = owned;
            if (lease == null) return;
            lease.released = true; lease.ended = true; lease.entry.invalid = true;
            mAllocatedConnections.remove(lease.entry.id); available.remove(lease.entry);
            mAvailableConnections.remove(lease.entry.id);
        }
        Lease discarded = lease;
        SQLExecutors.CONTROL.execute(() -> {
            try { discarded.entry.connection.abort(SQLExecutors.CONTROL); }
            catch (Throwable abortError) { SQLExecutors.report(abortError); }
            try { closePhysicalConnection(discarded.entry.connection); }
            catch (Throwable closeError) { SQLExecutors.report(closeError); }
            finally { removeEntry(discarded.entry); }
        });
    }

    /**
     * Closes a physical connection; adapters owning extra resources override this hook.
     *
     * @param connection connection for this operation
     * @throws SQLException the JDBC driver reports a database or connection error
     */
    protected void closePhysicalConnection(Connection connection) throws SQLException { connection.close(); }

    /** Detects JDBC connection failures without treating every SQL error as a broken session. */
    static boolean isConnectionFailure(Throwable error) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        while (error != null && seen.add(error)) {
            if (error instanceof SQLException sql && sql.getSQLState() != null && sql.getSQLState().startsWith("08")) return true;
            error = error.getCause();
        }
        return false;
    }

    /** Stops new borrows and closes idle resources; active leases are discarded when returned. */
    @Override public void close() {
        List<Entry> idle;
        synchronized (this) {
            closed = true; idle = new ArrayList<>(available); available.clear(); mAvailableConnections.clear();
            idle.forEach(entry -> entries.remove(entry.connection));
        }
        for (Entry entry : idle) try { closePhysicalConnection(entry.connection); }
        catch (SQLException error) { SQLExecutors.report(error); }
    }

    /**
     * Returns the adapter connection settings.
     *
     * @return the SQL connection options
     */
    public SQLConnectionOptions getSqlConnectionOptions() { return sqlConnectionOptions; }
    /**
     * Sets connection settings before opening this pool.
     *
     * @param options new SQL connection options
     */
    public void setSqlConnectionOptions(SQLConnectionOptions options) { sqlConnectionOptions = options; }
    /**
     * Returns a detached diagnostic snapshot; modifying it cannot change pool ownership.
     *
     * @return the available connections
     */
    public ConcurrentHashMap<Integer, Connection> getAvailableConnections() { return new ConcurrentHashMap<>(mAvailableConnections); }
    /**
     * Returns the number of active checkout handles.
     *
     * @return the allocated connection count
     */
    public synchronized int getAllocatedConnectionCount() { return leases.size(); }
    /**
     * Returns validation timeout in JDBC seconds.
     *
     * @return the validation timeout seconds
     */
    public int getValidationTimeoutSeconds() { return validationTimeoutSeconds; }
    /**
     * Sets a positive validation timeout, avoiding an unbounded driver validation call.
     *
     * @param seconds new validation timeout seconds
     */
    public void setValidationTimeoutSeconds(int seconds) {
        if (seconds <= 0) throw new IllegalArgumentException("Validation timeout must be positive");
        validationTimeoutSeconds = seconds;
    }
    /** Describes current capacity without exposing physical connections. */
    @Override public synchronized String toString() {
        return "[allocated-connections=" + leases.size() + ", available-connections=" + available.size()
                + ", creating=" + creating + ", poolsize=" + getPoolSize() + "]";
    }

    /** The callback and each native frame contribute independently to physical completion. */
    private static final class Checkout {
        static final Checkout UNTRACKED = new Checkout(null);

        private volatile CheckoutLifecycle lifecycle;
        private int physicalWork;
        private boolean callbackReturned;
        private Throwable cleanupFailure;

        Checkout(CheckoutLifecycle lifecycle) { this.lifecycle = lifecycle; }

        boolean startWork(AtomicBoolean resultDecided) {
            if (lifecycle == null) return !resultDecided.get();
            synchronized (this) {
                if (resultDecided.get()) return false;
                physicalWork++;
                return true;
            }
        }

        void retainWork() {
            if (lifecycle == null) return;
            synchronized (this) { physicalWork++; }
        }

        void cleanupFailed(Throwable failure) {
            if (lifecycle == null) return;
            synchronized (this) { if (cleanupFailure == null) cleanupFailure = failure; }
        }

        void endWork(Throwable failure) {
            if (lifecycle == null) return;
            synchronized (this) {
                if (cleanupFailure == null) cleanupFailure = failure;
                physicalWork--;
            }
            settle();
        }

        void reply(Handler<AsyncResult<Connection>> handler, AsyncResult<Connection> result) {
            CheckoutLifecycle captured = lifecycle;
            if (captured == null) { handler.handle(result); return; }
            try { captured.inScope(() -> handler.handle(result)); }
            finally {
                synchronized (this) { callbackReturned = true; }
                settle();
            }
        }

        private void settle() {
            CheckoutLifecycle captured;
            Throwable failure;
            synchronized (this) {
                if (lifecycle == null || !callbackReturned || physicalWork != 0) return;
                captured = lifecycle;
                failure = cleanupFailure;
                // A released proxy may outlive this checkout, but not its captured scope.
                lifecycle = null;
                cleanupFailure = null;
            }
            try { captured.completed(failure); }
            catch (Throwable observerFailure) { SQLExecutors.report(observerFailure); }
        }
    }

    /** Physical resource and its original reusable session state. */
    private static final class Entry {
        final Connection connection; final Baseline baseline; int id; volatile boolean invalid;
        volatile boolean exposed;
        /** Records a newly created physical connection. */
        Entry(Connection connection, Baseline baseline) { this.connection = connection; this.baseline = baseline; }
    }

    /** Captures optional JDBC properties once and resets only properties supported by the driver. */
    private static final class Baseline {
        final boolean readOnly; final int isolation; final String catalog;
        String schema; Integer holdability; Integer networkTimeout; boolean hasSchema;
        /** Reads the physical connection's default state before its first checkout. */
        Baseline(Connection connection) throws SQLException {
            readOnly = connection.isReadOnly(); isolation = connection.getTransactionIsolation(); catalog = connection.getCatalog();
            try { schema = connection.getSchema(); hasSchema = true; } catch (SQLFeatureNotSupportedException | AbstractMethodError ignored) { }
            try { holdability = connection.getHoldability(); } catch (SQLFeatureNotSupportedException | AbstractMethodError ignored) { }
            try { networkTimeout = connection.getNetworkTimeout(); } catch (SQLFeatureNotSupportedException | AbstractMethodError ignored) { }
        }
        /** Checks the whole session after a setter/unwrap; clean checkouts need no state reads. */
        void restore(Connection connection, boolean checkSessionState) throws SQLException {
            if (checkSessionState) {
                // A setter may also affect another setting, for example catalog and schema.
                if (connection.isReadOnly() != readOnly) connection.setReadOnly(readOnly);
                if (connection.getTransactionIsolation() != isolation) connection.setTransactionIsolation(isolation);
                if (!Objects.equals(connection.getCatalog(), catalog)) connection.setCatalog(catalog);
                if (hasSchema && !Objects.equals(connection.getSchema(), schema)) connection.setSchema(schema);
                if (holdability != null && connection.getHoldability() != holdability) connection.setHoldability(holdability);
                if (networkTimeout != null && connection.getNetworkTimeout() != networkTimeout)
                    connection.setNetworkTimeout(SQLExecutors.CONTROL, networkTimeout);
            }
            connection.clearWarnings();
            if (!connection.getAutoCommit()) connection.setAutoCommit(true);
        }
    }

    /** Per-checkout proxy tracks resources and makes stale releases harmless. */
    private final class Lease implements InvocationHandler {
        final Entry entry;
        final Connection handle;
        final Checkout checkout;
        final Map<Object, Object> resources = new IdentityHashMap<>();
        volatile boolean sessionStateChanged;
        volatile boolean released;
        boolean ended;
        /** Creates a new logical handle even when reusing the same physical connection. */
        Lease(Entry entry, Checkout checkout) {
            this.entry = entry;
            this.checkout = checkout;
            handle = (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class}, this);
        }
        /** Delegates JDBC calls and retains statements/results until explicitly closed or returned. */
        @Override public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if (name.equals("hashCode")) return System.identityHashCode(proxy);
            if (name.equals("equals")) return proxy == args[0];
            if (name.equals("toString")) return "SQLConnectionLease[" + entry.id + ", released=" + released + "]";
            if (name.equals("close")) { finishConnection(handle, false, false); return null; }
            if (name.equals("isClosed")) return released || entry.connection.isClosed();
            if (released) throw new SQLException("SQL connection lease has been released");
            // Mark before delegation: a setter can change driver state and then throw.
            switch (name) {
                case "setReadOnly", "setTransactionIsolation", "setCatalog", "setSchema",
                        "setHoldability", "setNetworkTimeout" -> sessionStateChanged = true;
            }
            // Escaped driver objects may be retained and used during later checkouts as well.
            if (name.equals("unwrap")) entry.exposed = true;
            if (name.equals("unwrap") && ((Class<?>) args[0]).isInstance(entry.connection)) return entry.connection;
            if (name.equals("isWrapperFor") && ((Class<?>) args[0]).isInstance(entry.connection)) return true;
            Object value = call(entry.connection, method, args);
            if (value instanceof DatabaseMetaData metadata) return Proxy.newProxyInstance(DatabaseMetaData.class.getClassLoader(),
                    new Class<?>[]{DatabaseMetaData.class}, (metadataProxy, metadataMethod, metadataArgs) -> {
                        if (released) throw new SQLException("SQL connection lease has been released");
                        if (metadataMethod.getName().equals("getConnection")) return handle;
                        if (metadataMethod.getName().equals("unwrap")) entry.exposed = true;
                        Object result = call(metadata, metadataMethod, metadataArgs);
                        return result instanceof ResultSet ? wrap(result, null) : result;
                    });
            if (value instanceof java.sql.Array) {
                // Drivers may require their own Array implementation in setArray/setObject.
                entry.exposed = true; // Array cursors can expose an unwrapped driver connection.
                synchronized (this) { resources.put(value, value); }
                return value;
            }
            return value instanceof Statement ? wrap(value, null) : value;
        }
        /** Wraps standard JDBC resources so getConnection/getStatement preserve the checkout handle. */
        synchronized Object wrap(Object resource, Object parent) {
            if (resource == null) return null;
            return resources.computeIfAbsent(resource, raw -> {
                Class<?> type = raw instanceof CallableStatement ? CallableStatement.class
                        : raw instanceof PreparedStatement ? PreparedStatement.class
                        : raw instanceof Statement ? Statement.class : raw instanceof java.sql.Array ? java.sql.Array.class : ResultSet.class;
                // Some drivers return the result set itself from getMetaData().
                Class<?>[] interfaces = type == ResultSet.class && raw instanceof ResultSetMetaData
                        ? new Class<?>[]{ResultSet.class, ResultSetMetaData.class} : new Class<?>[]{type};
                return Proxy.newProxyInstance(type.getClassLoader(), interfaces, (proxy, method, args) -> {
                    String name = method.getName();
                    if (name.equals("getConnection")) return handle;
                    if (name.equals("getStatement") && parent != null) return parent;
                    if (name.equals("close") || name.equals("free")) {
                        synchronized (Lease.this) { resources.remove(raw); }
                        try { return call(raw, method, args); }
                        catch (Throwable cleanup) { checkout.cleanupFailed(cleanup); throw cleanup; }
                    }
                    if (released) throw new SQLException("SQL connection lease has been released");
                    if (name.equals("unwrap")) entry.exposed = true;
                    boolean executing = raw instanceof Statement && name.startsWith("execute");
                    if (executing && (!name.equals("executeQuery") || raw instanceof CallableStatement)) sessionStateChanged = true;
                    Object result;
                    try { result = call(raw, method, args); }
                    catch (Throwable error) {
                        if (executing) sessionStateChanged = true;
                        throw error;
                    }
                    // Metadata result sets can return a driver statement with no wrapped parent.
                    if (result instanceof Statement) entry.exposed = true;
                    return result instanceof ResultSet ? wrap(result, proxy instanceof Statement ? proxy : null) : result;
                });
            });
        }
        /** Closes every remaining JDBC resource while preserving all cleanup errors. */
        synchronized void closeResources() throws Exception {
            Exception failure = null;
            for (Object resource : new ArrayList<>(resources.keySet())) {
                try { if (resource instanceof java.sql.Array array) array.free(); else ((AutoCloseable) resource).close(); }
                catch (Exception error) { if (failure == null) failure = error; else failure.addSuppressed(error); }
            }
            resources.clear(); if (failure != null) throw failure;
        }
    }

    /** Unwraps reflective failures so callers receive the driver's original SQLException. */
    private static Object call(Object target, Method method, Object[] args) throws Throwable {
        try { return method.invoke(target, args); }
        catch (InvocationTargetException error) { throw error.getCause(); }
    }
}
