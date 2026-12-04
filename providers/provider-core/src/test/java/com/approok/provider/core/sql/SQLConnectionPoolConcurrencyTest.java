package com.approok.provider.core.sql;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.approok.core.Context;
import com.approok.core.WiRetry;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.log.Logger;

class SQLConnectionPoolConcurrencyTest {

	@ParameterizedTest(name = "blocked query, reused connections = {0}")
	@ValueSource(booleans = { false, true })
	void blockedProviderQueryDoesNotBlockAnotherQuery(boolean reuse) throws Exception {
		CountDownLatch queryStarted = new CountDownLatch(1);
		CountDownLatch finishQuery = new CountDownLatch(1);
		TestPool pool = new TestPool(2, queryStarted, finishQuery);
		SQLProvider provider = provider(pool);
		if (reuse) {
			Connection first = borrow(pool, true).result();
			Connection second = borrow(pool, true).result();
			pool.releaseConnection(first);
			pool.releaseConnection(second);
		}
		ExecutorService requests = Executors.newFixedThreadPool(2);
		CompletableFuture<AsyncResult<QueryResult>> slow = new CompletableFuture<>();
		CompletableFuture<AsyncResult<QueryResult>> fast = new CompletableFuture<>();
		java.util.concurrent.Future<?> slowRequest = requests.submit(
				() -> provider.executeQuery("select blocked_value", slow::complete));
		try {
			assertTrue(queryStarted.await(3, TimeUnit.SECONDS), "First query did not reach JDBC");
			java.util.concurrent.Future<?> fastRequest = requests.submit(
					() -> provider.executeQuery("select 1", fast::complete));
			AsyncResult<QueryResult> reply;
			try {
				reply = fast.get(2, TimeUnit.SECONDS);
			} catch (java.util.concurrent.TimeoutException e) {
				fail("Second query was blocked by the first query's pool monitor", e);
				return;
			}
			assertTrue(reply.succeeded());
			assertEquals(1, reply.result().toJsonArray().getFirst().getInteger("value"));
			assertFalse(slow.isDone(), "First query must still be waiting at JDBC");
			assertEquals(1, finishQuery.getCount());
			fastRequest.get(2, TimeUnit.SECONDS);
		} finally {
			finishQuery.countDown();
			slowRequest.get(3, TimeUnit.SECONDS);
			requests.shutdownNow();
			assertTrue(requests.awaitTermination(3, TimeUnit.SECONDS));
		}
		assertTrue(slow.get(2, TimeUnit.SECONDS).succeeded());
		assertEquals(7, slow.join().result().toJsonArray().getFirst().getInteger("value"));
		assertEquals(2, pool.created.size());
		assertEquals(2, pool.getAvailableConnections().size());
		for (JdbcConnection connection : pool.created) {
			assertEquals(0, connection.commits);
			assertEquals(0, connection.rollbacks);
			assertEquals(1, connection.queries);
		}
	}

	@Test
	void exhaustedPoolReportsFailureWhileAnotherCallbackIsStillRunning() throws Exception {
		TestPool pool = new TestPool(1, null, null);
		CountDownLatch entered = new CountDownLatch(1);
		CountDownLatch finish = new CountDownLatch(1);
		ExecutorService requests = Executors.newFixedThreadPool(2);
		java.util.concurrent.Future<?> held = requests.submit(() -> pool.getConnection(result -> {
			assertTrue(result.succeeded());
			entered.countDown();
			await(finish);
			pool.releaseConnection(result.result());
		}));
		try {
			assertTrue(entered.await(3, TimeUnit.SECONDS));
			AsyncResult<Connection> result = requests.submit(() -> borrow(pool, true)).get(2, TimeUnit.SECONDS);
			assertTrue(result.failed());
			assertEquals("Maximum pool size reached, no available connections!", result.cause().getMessage());
			assertEquals(1, pool.created.size());
		} finally {
			finish.countDown();
			held.get(3, TimeUnit.SECONDS);
			requests.shutdownNow();
			assertTrue(requests.awaitTermination(3, TimeUnit.SECONDS));
		}
	}

	@ParameterizedTest(name = "caller finishes transaction with commit = {0}")
	@ValueSource(booleans = { false, true })
	void callerKeepsOwnershipOfTransactionAndConnectionCanBeReused(boolean commit) throws Exception {
		TestPool pool = new TestPool(1, null, null);
		Connection connection = borrow(pool, false).result();
		JdbcConnection jdbc = pool.created.getFirst();
		assertFalse(connection.getAutoCommit());
		assertEquals(List.of(false), jdbc.autoCommitChanges);
		assertEquals(0, jdbc.commits);
		assertEquals(0, jdbc.rollbacks);
		assertTrue(borrow(pool, true).failed(), "In-use transaction must not be leased twice");
		assertFalse(connection.getAutoCommit());
		if (commit) connection.commit(); else connection.rollback();
		pool.releaseConnection(connection);
		assertEquals(commit ? 1 : 0, jdbc.commits);
		assertEquals(commit ? 1 : 2, jdbc.rollbacks);
		assertEquals(List.of(false, true), jdbc.autoCommitChanges, "Release restores safe auto-commit mode after rollback");
		Connection next = borrow(pool, true).result();
        assertNotSame(connection, next);
        assertSame(jdbc.connection, physical(next, jdbc));
        assertTrue(next.getAutoCommit());
		assertEquals(List.of(false, true, true), jdbc.autoCommitChanges);
		assertEquals(commit ? 1 : 0, jdbc.commits);
		assertEquals(commit ? 1 : 2, jdbc.rollbacks);
		pool.releaseConnection(next);
	}

	@Test
	void callbackExceptionIsNotConvertedIntoASecondConnectionResult() {
		TestPool pool = new TestPool(1, null, null);
		IllegalStateException original = new IllegalStateException("consumer failed");
		AtomicInteger calls = new AtomicInteger();
		IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> pool.getConnection(result -> {
			calls.incrementAndGet();
			assertTrue(result.succeeded());
			pool.releaseConnection(result.result());
			throw original;
		}));
		assertSame(original, thrown);
		assertEquals(1, calls.get());
		assertEquals(1, pool.getAvailableConnections().size());
	}

	@Test
	void acquisitionFailurePreservesCauseAndCallsBackWithoutPoolMonitor() {
		TestPool pool = new TestPool(1, null, null);
		SQLException original = new SQLException("connection refused", "08001");
		pool.createFailure = original;
		pool.getConnection(result -> {
			assertFalse(Thread.holdsLock(pool), "Failure callback holds pool monitor");
			assertTrue(result.failed());
			assertSame(original, result.cause());
		});
	}

	@Test
	void concurrentBorrowersDoNotExceedCapacityOrShareAnInUseConnection() throws Exception {
		TestPool pool = new TestPool(3, null, null);
		CountDownLatch start = new CountDownLatch(1);
		CountDownLatch borrowed = new CountDownLatch(20);
		CountDownLatch release = new CountDownLatch(1);
		ConcurrentLinkedQueue<Connection> leases = new ConcurrentLinkedQueue<>();
		AtomicInteger rejected = new AtomicInteger();
		ExecutorService requests = Executors.newFixedThreadPool(20);
		List<java.util.concurrent.Future<?>> pending = new ArrayList<>();
		for (int i = 0; i < 20; i++) {
			pending.add(requests.submit(() -> {
				await(start);
				pool.getConnection(result -> {
					assertFalse(Thread.holdsLock(pool));
					if (result.failed()) {
						assertEquals("Maximum pool size reached, no available connections!", result.cause().getMessage());
						rejected.incrementAndGet();
						borrowed.countDown();
					} else {
						leases.add(result.result());
						borrowed.countDown();
						await(release);
						pool.releaseConnection(result.result());
					}
				});
			}));
		}
		start.countDown();
		try {
			assertTrue(borrowed.await(3, TimeUnit.SECONDS));
			assertEquals(3, leases.size());
			assertEquals(3, leases.stream().distinct().count());
			assertEquals(17, rejected.get());
			assertEquals(3, pool.created.size());
			assertTrue(pool.getAvailableConnections().isEmpty());
		} finally {
			release.countDown();
			requests.shutdown();
			if (!requests.awaitTermination(3, TimeUnit.SECONDS)) {
				requests.shutdownNow();
				fail("Borrowers did not finish after releasing the test gate");
			}
		}
		for (java.util.concurrent.Future<?> request : pending) request.get(2, TimeUnit.SECONDS);
		assertEquals(3, pool.getAvailableConnections().size());
	}

	@Test
	void retryReservesConnectionAtomicallyBeforeCompletingAndPreservesTransactionMode() throws Exception {
		try (ManualRetryContext context = new ManualRetryContext()) {
			TestPool pool = new TestPool(1, null, null);
			pool.setContext(context);
			Connection held = borrow(pool, true).result();
			pool.setRetriesCount(3);
			pool.setRetriesDelay(10);
			CompletableFuture<AsyncResult<Connection>> first = new CompletableFuture<>();
			CompletableFuture<AsyncResult<Connection>> second = new CompletableFuture<>();
			pool.getConnection(false, first::complete);
			pool.getConnection(false, second::complete);
			assertEquals(2, context.attempts.size());
			context.attempts.get(0).run();
			assertFalse(first.isDone());
			pool.releaseConnection(held);
			context.attempts.get(0).run();
			assertSame(pool.created.getFirst().connection, physical(first.join().result(), pool.created.getFirst()));
            held = first.join().result();
			assertFalse(held.getAutoCommit());
			context.attempts.get(1).run();
			assertFalse(second.isDone(), "Retry must wait while another borrower owns the connection");
			held.rollback();
			pool.releaseConnection(held);
			context.attempts.get(1).run();
			assertSame(pool.created.getFirst().connection, physical(second.join().result(), pool.created.getFirst()));
            held = second.join().result();
			assertFalse(held.getAutoCommit());
			held.commit();
			pool.releaseConnection(held);
			assertEquals(1, pool.created.size());
		}
	}

	@Test
	void retryFinalAttemptCannotDeliverSuccessThenTimeoutOrLeaseAgain() {
		try (ManualRetryContext context = new ManualRetryContext()) {
			TestPool pool = new TestPool(1, null, null);
			pool.setContext(context);
			Connection held = borrow(pool, true).result();
			pool.setRetriesCount(3);
			pool.setRetriesDelay(10);
			AtomicInteger calls = new AtomicInteger();
			pool.getConnection(result -> {
				assertFalse(Thread.holdsLock(pool));
				assertTrue(result.succeeded());
				assertNotSame(held, result.result());
                assertSame(pool.created.getFirst().connection, physical(result.result(), pool.created.getFirst()));
				calls.incrementAndGet();
				pool.releaseConnection(result.result());
			});
			context.attempts.getFirst().run();
			context.attempts.getFirst().run();
			pool.releaseConnection(held);
			context.attempts.getFirst().run();
			context.timeouts.getFirst().run();
			context.attempts.getFirst().run();
			assertEquals(1, calls.get());
			assertEquals(1, pool.getAvailableConnections().size());
			assertEquals(1, pool.created.size());
		}
	}

	@Test
	void retryAcquisitionFailurePreservesOriginalJdbcCause() {
		try (ManualRetryContext context = new ManualRetryContext()) {
			TestPool pool = new TestPool(1, null, null);
			pool.setContext(context);
			Connection held = borrow(pool, true).result();
			pool.setRetriesCount(3);
			pool.setRetriesDelay(10);
			CompletableFuture<AsyncResult<Connection>> reply = new CompletableFuture<>();
			pool.getConnection(false, result -> {
				assertFalse(Thread.holdsLock(pool));
				reply.complete(result);
			});
			SQLException original = new SQLException("cannot set transaction mode", "08006");
			pool.created.getFirst().modeFailure = original;
			pool.releaseConnection(held);
			context.attempts.getFirst().run();
			assertTrue(reply.join().failed());
			assertSame(original, reply.join().cause());
			assertEquals(1, pool.created.size());
		}
	}

	@Test
	void retryExhaustionDoesNotCompleteTwiceOrBorrowAfterTimeout() {
		try (ManualRetryContext context = new ManualRetryContext()) {
			TestPool pool = new TestPool(1, null, null);
			pool.setContext(context);
			Connection held = borrow(pool, true).result();
			pool.setRetriesCount(3);
			pool.setRetriesDelay(10);
			AtomicInteger calls = new AtomicInteger();
			pool.getConnection(result -> {
				assertFalse(Thread.holdsLock(pool));
				assertTrue(result.failed());
				assertEquals("Maximum pool size reached, no available connections!", result.cause().getMessage());
				calls.incrementAndGet();
			});
			for (int i = 0; i < 3; i++) context.attempts.getFirst().run();
			context.timeouts.getFirst().run();
			pool.releaseConnection(held);
			context.attempts.getFirst().run();
			context.timeouts.getFirst().run();
			assertEquals(1, calls.get());
			assertEquals(1, pool.getAvailableConnections().size());
		}
	}

    private static Connection physical(Connection handle, JdbcConnection expected) {
        try { return handle.unwrap(Connection.class); }
        catch (SQLException error) { throw new AssertionError(error); }
    }

	private static AsyncResult<Connection> borrow(SQLConnectionPool pool, boolean autoCommit) {
		CompletableFuture<AsyncResult<Connection>> result = new CompletableFuture<>();
		pool.getConnection(autoCommit, borrowed -> {
			assertFalse(Thread.holdsLock(pool), "Connection callback holds pool monitor");
			result.complete(borrowed);
		});
		return result.join();
	}

	private static SQLProvider provider(SQLConnectionPool pool) {
		SQLProvider provider = new SQLProvider() {
			@Override public String generateLimittedQuery(String query, long size) { throw new AssertionError("Unexpected pagination"); }
			@Override public String generateSeekQuery(String query, long offset, long size) { throw new AssertionError("Unexpected pagination"); }
		};
		provider.setConnectionPool(pool);
		return provider;
	}

	private static final class TestPool extends SQLConnectionPool {
		final List<JdbcConnection> created = new CopyOnWriteArrayList<>();
		final CountDownLatch queryStarted;
		final CountDownLatch finishQuery;
		SQLException createFailure;
		TestPool(int size, CountDownLatch started, CountDownLatch finish) {
			super(null);
			setPoolSize(size);
			queryStarted = started;
			finishQuery = finish;
		}
		@Override public Connection createConnection() throws SQLException {
			if (createFailure != null) throw createFailure;
			JdbcConnection jdbc = new JdbcConnection(this);
			created.add(jdbc);
			return jdbc.connection;
		}
	}

	/** Only the JDBC calls made by the tested production paths are allowed. No sockets or database. */
	private static final class JdbcConnection {
		final Connection connection;
		final List<Boolean> autoCommitChanges = new ArrayList<>();
		boolean autoCommit = true;
		boolean closed;
		int commits;
		int rollbacks;
		int queries;
		SQLException modeFailure;
		JdbcConnection(TestPool pool) {
			connection = proxy(Connection.class, (object, method, args) -> switch (method.getName()) {
				case "hashCode" -> System.identityHashCode(object);
				case "equals" -> object == args[0];
				case "toString" -> "OfflineJdbcConnection";
				case "isClosed" -> closed;
				case "isValid" -> !closed;
				case "getAutoCommit" -> autoCommit;
                case "isReadOnly" -> false;
                case "getTransactionIsolation" -> Connection.TRANSACTION_READ_COMMITTED;
                case "getCatalog", "getSchema" -> null;
                case "getHoldability" -> ResultSet.CLOSE_CURSORS_AT_COMMIT;
                case "getNetworkTimeout" -> 0;
                case "clearWarnings" -> null;
				case "setAutoCommit" -> {
					if (modeFailure != null) throw modeFailure;
					autoCommit = (boolean) args[0]; autoCommitChanges.add(autoCommit); yield null;
				}
				case "commit" -> { assertFalse(autoCommit); commits++; yield null; }
				case "rollback" -> { assertFalse(autoCommit); rollbacks++; yield null; }
				case "close" -> { closed = true; yield null; }
				case "createStatement" -> statement(pool);
				default -> throw new AssertionError("Unexpected JDBC call: " + method);
			});
		}
		Statement statement(TestPool pool) {
			return proxy(Statement.class, (object, method, args) -> switch (method.getName()) {
				case "close" -> null;
				case "executeQuery" -> {
					queries++;
					String sql = (String) args[0];
					if (sql.equals("select blocked_value")) {
						pool.queryStarted.countDown();
						await(pool.finishQuery);
						yield row(7);
					}
					assertEquals("select 1", sql, "Unexpected SQL");
					yield row(1);
				}
				default -> throw new AssertionError("Unexpected statement call: " + method);
			});
		}
	}

	private static ResultSet row(int value) {
		ResultSetMetaData metadata = proxy(ResultSetMetaData.class, (object, method, args) -> switch (method.getName()) {
			case "getColumnCount" -> 1;
			case "getColumnName", "getColumnLabel" -> "value";
			case "getColumnType" -> Types.INTEGER;
			case "getColumnTypeName" -> "int4";
			case "getColumnClassName" -> Integer.class.getName();
			case "getColumnDisplaySize", "getPrecision" -> 10;
			case "getScale" -> 0;
			case "getCatalogName", "getSchemaName", "getTableName" -> "";
			default -> throw new AssertionError("Unexpected metadata call: " + method);
		});
		AtomicInteger position = new AtomicInteger();
		return proxy(ResultSet.class, (object, method, args) -> switch (method.getName()) {
			case "getMetaData" -> metadata;
			case "next" -> position.getAndIncrement() == 0;
			case "getObject" -> { assertEquals(1, args[0]); yield value; }
			case "close" -> null;
			default -> throw new AssertionError("Unexpected result set call: " + method);
		});
	}

	private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
		return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler));
	}

	private static void await(CountDownLatch latch) {
		try {
			if (!latch.await(10, TimeUnit.SECONDS)) throw new AssertionError("Test gate was not released");
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new AssertionError(e);
		}
	}

	private static final class ManualRetryContext extends Context implements AutoCloseable {
		final List<Runnable> attempts = new ArrayList<>();
		final List<Runnable> timeouts = new ArrayList<>();
		ManualRetryContext() {
			super(new AppRookConfig());
			logger(Logger.create());
		}
		@Override public <T> long retry(WiRetry<T> controller, Handler<AsyncResult<T>> action, int count, int delay) {
			assertEquals(3, count);
			assertEquals(10, delay);
			controller.onComplate(action);
			attempts.add(controller);
			timeouts.add(() -> action.handle(Future.failedFuture("Could not completed in given number of retry attempts")));
			return attempts.size();
		}
		@Override public void close() {
			getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
			getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
		}
	}
}
