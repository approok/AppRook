# SQL transactions

SQLProvider supports a transaction across dependent reads, updates, inserts and batches on one database connection. Use withTransaction for a managed asynchronous scope, or beginTransaction when the caller must explicitly decide between commit and rollback. The same SQLTransaction object keeps its exclusive connection between callbacks.

## Managed scope

Complete the work Promise after the last required SQL callback. Returning from the body does not commit. A failed Promise, SQL error, conversion error, thrown continuation or timeout stops further work and requests rollback. The outer callback runs after database finalization and connection cleanup.

```java
provider.<Long>withTransaction((tx, done) -> {
    tx.executeQuery("select customer_id from orders where id = ?",
        QueryParameter.create().addLong(orderId), selected -> {
            if (selected.failed()) { done.tryFail(selected.cause()); return; }
            try {
                long customerId = selected.result().toJsonArray()
                    .getFirst().getLong("customer_id");
                tx.executeUpdate("update customers set last_order_id = ? where id = ?",
                    QueryParameter.create().addLong(orderId).addLong(customerId), updated -> {
                        if (updated.failed()) done.tryFail(updated.cause());
                        else if (updated.result().getAffectedRowCount() != 1)
                            done.tryFail("Customer update rejected");
                        else done.tryComplete(customerId);
                    });
            } catch (Exception error) {
                done.tryFail(error);
            }
        });
}, completed -> {
    if (completed.succeeded()) {
        // The final commit and pool cleanup have completed.
    } else {
        // Inspect SQLTransactionException.getOutcome() before considering a retry.
    }
});
```

Configure column casing, for example LOWER for the names above, and the locking/conditional updates required by the application's business invariant. AppRook Future currently has completion listeners rather than compose/map; the supplied Promise bridges asynchronous work without inventing those methods. Managed bodies must finish that Promise instead of calling manual commit or rollback.

## Explicit management

```java
provider.beginTransaction(started -> {
    if (started.failed()) { /* report acquisition/setup failure */ return; }
    SQLTransaction tx = started.result();
    tx.executeUpdate("insert into audit_log(event_name) values(?)",
        QueryParameter.create().addString("started"), written -> {
            if (written.failed()) return; // The transaction automatically rolls back.
            if (shouldKeepChanges) tx.commit(finished -> { /* inspect final outcome */ });
            else tx.rollback(finished -> { /* earlier steps were rolled back */ });
        });
    tx.onComplete(finished -> { /* also observes automatic failure/deadline cleanup */ });
});
```

closeAsync rolls back an unfinished handle. After finalization starts it observes that final result. Repeating the same finalizer does not issue another JDBC call; a competing incompatible finalizer fails. SQL submitted after finalization is rejected. Dependent operations must be chained from results. Concurrent submissions to one handle execute in accepted order without overlapping JDBC calls; separate transactions may execute concurrently within pool capacity.

## Queries and batch operations

- executeQuery materializes detached rows and closes ResultSet/Statement before delivering them. Optional type, decryption and casing arguments use the same connection. Conversion failures are failures, rather than fabricated cell values.
- executeUpdate and executeStatement execute even when parameters are null. executeInsert requests JDBC generated keys and returns detached key rows in SQLUpdateResult.
- executeBatch/executeBatchStatement and insertRows chunk execution without intermediate commits. A failed batch rolls back the entire transaction, including earlier successful chunks. SQLBatchResult preserves per-command JDBC update counts.
- createArray creates an array on the transaction's connection and frees it during final cleanup. Do not access its driver resources concurrently with transaction work or after completion.

Standalone provider batch methods retain independent chunk commits. batchSize=-1 now executes one complete list and commits once, matching their documented meaning. Zero and values below -1 fail. Failed chunks roll back before reuse; continueOnError may return a list containing FAIL entries and a FAIL summary while successful earlier chunks remain committed. Commit failures never enter continueOnError. EventBus notification failures cannot change a chunk's database outcome.

## Deadlines and failure outcomes

TransactionOptions values are milliseconds and are copied at begin. Defaults are 30 seconds to acquire/setup, 60 seconds total transaction lifetime, 30 seconds idle between operations, no extra per-statement limit, and 5 seconds cleanup grace. Positive acquire/cleanup limits are required; zero disables the total/idle/statement limit. JDBC query timeouts round up to whole seconds, while a separate timer enforces the configured statement interval.

```java
TransactionOptions options = new TransactionOptions()
    .setAcquireTimeoutMillis(5_000)
    .setTimeoutMillis(20_000)
    .setIdleTimeoutMillis(5_000)
    .setStatementTimeoutMillis(3_000)
    .setCleanupTimeoutMillis(2_000)
    .setIsolation(Connection.TRANSACTION_READ_COMMITTED);

provider.setTransactionOptions(options);
// Or builder.withTransactionOptions(options) and builder.withJdbcExecutor(executor).
```

cancel requests Statement.cancel on a separate control executor, then waits for rollback. If the driver cannot stop or finish cleanup within the grace period, the connection is quarantined and abort/physical close is requested. It is never returned for another checkout while the old work can still use it. Driver abort/close itself can remain blocked; the quarantined slot stays unavailable until physical disposal finishes.

An explicit rollback also bounds waiting for an in-flight statement by the cleanup grace period. Acquisition/setup is bounded by acquireTimeoutMillis; cancel is available after beginTransaction delivers its handle.

SQLTransactionException retains the phase, JDBC cause/SQLState/vendor error where available, suppressed cleanup failures and an independent database outcome:

| Outcome | Meaning |
| --- | --- |
| NOT_STARTED | Acquisition or setup failed before application work started. |
| COMMITTED | Commit was acknowledged. A later cleanup failure can still produce an exception with this outcome; replay can duplicate the operation. |
| ROLLED_BACK | Rollback was acknowledged, or a JDBC SQLTransactionRollbackException established an abort. |
| UNKNOWN | The provider cannot establish the final outcome, for example after losing a commit reply. Reconcile through an application operation ID; automatic replay is not performed. |

Calling cancel after commit is in flight cannot promise rollback. The first finalizer owns completion; callbacks settle once even if a late JDBC response arrives after a deadline. Application callbacks must remain short because they run with the transaction's serial work. The provider uses a bounded JDBC executor for acquisition attempts, SQL, conversion and finalization. An application-supplied executor must keep blocking work away from Context/event loop threads.

## Pool and migration rules

Every checkout now returns a distinct Connection handle. Release, close and discard validate that handle's ownership. Physical reuse is still possible; object identity across borrows is no longer a supported assumption. Vendor-specific callers should use unwrap instead of casting the handle to a driver Connection type. Keep the returned handle for release; do not return an unwrapped physical connection.

Raw getConnection remains a synchronous, low-level API. It sets the requested auto-commit mode directly. releaseConnection/Connection.close closes tracked resources, rolls back unfinished manual work and restores the baseline before reuse. Complete explicit commit/rollback before release. Cleanup can block the calling thread, so use the provider transaction API in event loop applications. getAvailableConnections now returns a diagnostic snapshot; modifying it does not mutate the pool. Use pool.close for shutdown. Existing active raw leases are discarded when returned after shutdown.

The pool restores supported isolation, read-only, catalog, schema, holdability, network timeout and warnings after acknowledged finalization. Arbitrary session SQL settings are outside that reset contract; applications that change vendor session state need a dedicated pool/reset policy. The pool performs network creation/validation outside its accounting monitor and uses a configurable positive validation timeout in JDBC seconds.

Clean query checkouts skip session-property reads on return. A supported JDBC session setter marks the entire session for checking before the driver call, including when that call throws. All supported properties are then checked because a setter can affect another property, such as catalog changing schema. Non-query statement execution, callable execution and failed query execution also retain the full check. Warnings, tracked resources, unfinished-work rollback and auto-commit restoration are always handled. An unwrap attempt on a connection, statement, result set or database metadata permanently enables full checks for that physical connection; driver arrays and other exposed driver statements do so as well. This remains necessary on later checkouts because callers can retain driver objects. Use JDBC setters for session changes; SQL functions that alter vendor session state remain outside the reset contract above.

Cursor queries retain their lease until QueryResult.close; manual ResultSet/Statement close plus release remains available. Standalone createArray retains its lease until Array.free. Use transaction-bound arrays when related SQL must share that connection. Metadata collection runs sequentially on the JDBC executor and returns its lease after completion.

MySQL, PostgreSQL and SQL Server inherit the shared execution lifecycle. Oracle and YugabyteDB also use that lifecycle rather than adapter-specific worker wrappers. Both Oracle connection modes honor pool capacity; Oracle PooledConnection physical owners are retained and closed on discard/shutdown.

## Standalone query cost in 9.3.16

The supplied listPersonnel trace records 218 ms outside the COUNT execution interval and 324 ms outside the page execution interval: 542 ms in total. The JDBC intervals total 397 ms (70 + 327), so the two query totals add to 939 ms. The reported Data total is 944 ms and the Func-to-Data round trip is approximately 948 ms. Those outer differences are small in this trace; they do not identify where the 542 ms inside the query lifecycles was spent. No live service, database or benchmark was run for this investigation.

The execution path is `standalone -> acquireAsync -> SQLExecution.query -> finishConnection -> callback`. The callback continues on the acquisition worker; there is no separate query task enqueued between acquisition and execution. Acquisition retries, when needed, can schedule additional executor submissions.

| Phase | Included in QueryResult.getDuration()? | Work and possible database trips |
| --- | --- | --- |
| Executor queue / retry delay | No | Wait before an acquisition attempt runs; no JDBC execution yet. |
| Acquisition / validation | No | Reserve an idle connection or create one; reused connections still run isClosed, bounded isValid and the adapter health hook. Initial physical creation also captures the baseline once. |
| Statement / bind / execute | Yes | Timer starts before createStatement/prepareStatement and stops after executeQuery returns, before QueryResult initialization. Includes driver and network work, not just database CPU. |
| Column metadata | No | QueryResult.initFields calls Column.fromMetaData. Source schema/table and some type descriptions can cause driver catalog queries on a metadata cache miss. |
| Materialization | No | ResultSet.next/getObject, conversion, decryption and JSON allocation; a driver may fetch additional rows here. |
| Resource and pool cleanup | No | Close result set/statement, close remaining tracked resources, rollback if needed, restore session settings, clear warnings and restore auto-commit. |
| Callback and caller accounting | No | Delivery follows cleanup; any caller-side scheduling/accounting depends on where the outer timer starts/stops. |

For an actual millisecond split, measure monotonic boundaries at executor submission/attempt start, validation entry/exit, SQLExecution.query entry/execute return, initFields entry/exit, row conversion completion, resource close, finishConnection completion and callback delivery. The supplied aggregate timers cannot recover those separate durations. The disconnected regressions verify the phase ordering and JDBC call counts rather than claiming a latency improvement.

Local Maven source artifacts for 9.3.13, 9.3.14, 9.3.15 and 9.3.16 were compared. Reuse validation with isValid and eager Column.fromMetaData source-table lookup already exist in 9.3.13. Baseline capture/restore was added in 9.3.14; SQLConnectionPool source is identical across the published 9.3.14–16 artifacts after line-ending normalization. Git introduces the lifecycle/reset in `c8ed5a0` and has no subsequent pool implementation change through the 9.3.16 HEAD used here. Removing reset entirely would restore the earlier isolation/resource leaks.

The locally cached Yugabyte driver 42.7.3-yb-4 source confirms that PgConnection.isValid sends an empty query (ordinary, non-replication connections), getTransactionIsolation sends `SHOW TRANSACTION ISOLATION LEVEL`, and getSchema sends `select current_schema()`. PgResultSetMetaData.getSchemaName/getTableName can reach fetchFieldMetaData and query pg_catalog. That driver already caches source-field metadata; a miss is not necessarily one extra trip per column, and expression-only COUNT fields need not have a source table to look up. The provider retains eager column descriptions so detached getFields callers keep their existing table/schema metadata.

The fix removes unconditional session getter checks only for successful ordinary query checkouts with no session mutation or driver-object escape. In the repeated-query regression, two warm checkouts now make zero isolation/schema reads on return, versus two of each previously: four avoidable driver queries removed on the identified Yugabyte path. Both health validations, metadata, row conversion, resource closes and warning cleanup remain. First-connection baseline reads, dirty-session resets, driver catalog queries and executor waiting can still cost time. The 542 ms is therefore not presented as the reset cost or as a predicted saving. No application-specific metric fields, alternative pool, metadata cache or query runner are introduced.

## Scope and verification

Atomicity covers transactional reads/DML through one connection. Do not issue direct COMMIT/ROLLBACK/BEGIN or auto-commit SQL inside transaction statements. DDL, stored procedures that end their own transaction, MySQL nontransactional tables and vendor implicit commits can break that boundary. Savepoints, nested scopes and coordination across independent database connections are not implemented. Reconnection creates a new transaction, never a continuation of the old one.

The regression suite uses real in-memory H2 transactions plus controlled JDBC fault injection. It covers dependent results, generated keys, partial batch failure, missing parameters, pool ownership/capacity, rollback/reset, callback/Promise completion, races, deadlines/cancellation, late acquisition/setup and ambiguous commit. Adapter entrypoints are tested against H2; Oracle logical/physical ownership is tested with substitute DataSources. These tests do not certify live MySQL/PostgreSQL/SQL Server/Oracle/YugabyteDB server semantics or network failover.

The opt-in [live integration suite](sql-integration-tests.md) applies the same transaction contract to all five real engines using their production adapters, pools and drivers, including both Oracle connection modes. It can start disposable Testcontainers servers or connect to dedicated external test endpoints. Live verification remains pending until those environments are available; compilation and preflight failures are not live compatibility results.

From the AppRook root, run `pwsh -File providers/scripts/test-sql.ps1`. The root reactor builds the provider modules and their framework dependencies from source. Use `-Offline` for cached dependencies or `-Settings path/to/settings.xml` to select Maven settings.

The primary implementation lives in [SQLProvider](../provider-core/src/main/java/com/approok/provider/core/sql/SQLProvider.java), [SQLTransaction](../provider-core/src/main/java/com/approok/provider/core/sql/SQLTransaction.java), [SQLConnectionPool](../provider-core/src/main/java/com/approok/provider/core/sql/SQLConnectionPool.java), and [TransactionOptions](../provider-core/src/main/java/com/approok/provider/core/sql/TransactionOptions.java). Public methods in these classes include Javadoc.
