package provider.test;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import com.approok.provider.yugabytedb.YgSQLConnectionOptions;
import com.approok.provider.yugabytedb.YgSQLConnectionPool;

/**
 * Manual YugabyteDB cluster/failover integration test.
 *
 * <p>The test is opt-in because it connects to a real database. Example:</p>
 *
 * <pre>
 * mvn -Dtest=provider.test.ygbTest -Dyb.test.enabled=true \
 *     -Dyb.password=PASSWORD \
 *     -Dyb.additionalEndpoints=10.0.0.2:5433,10.0.0.3:5433 \
 *     -Dyb.iterations=60 -Dyb.delayMillis=1000 test
 * </pre>
 *
 * <p>During the iterations, stop the node printed in the console to observe
 * whether a later request recovers through another endpoint.</p>
 */
public class ygbTest {


	private static final String NODE_QUERY = "SELECT inet_server_addr()::text AS server_address, "
			+ "inet_server_port() AS server_port, current_database() AS database_name";

	@Test
	void testConnectionOptions() throws Exception {
		assumeTrue(Boolean.parseBoolean(setting("yb.test.enabled", "YB_TEST_ENABLED", "false")),
				"Real YugabyteDB test is disabled. Set -Dyb.test.enabled=true to run it.");
		runClusterTest(TestSettings.fromSystem());
	}

	/**
	 * Allows running the same test directly from an IDE as a Java application.
	 */
	public static void main(String[] args) throws Exception {
		runClusterTest(TestSettings.fromSystem());
	}

	private static void runClusterTest(TestSettings settings) throws Exception {
		YgSQLConnectionOptions options = new YgSQLConnectionOptions();
		options.setHost(settings.host());
		options.setPort(settings.port());
		options.setDatabase(settings.database());
		options.setUser(settings.user());
		options.setPassword(settings.password());
		options.setAdditionalEndpoints(settings.additionalEndpoints());
		options.setLoadBalance(true);
		options.setTcpKeepAlive(true);
		options.setConnectTimeOut(settings.connectTimeoutSeconds());
		options.setSocketTimeout(settings.socketTimeoutSeconds());
		options.buildURL();

		YgSQLConnectionPool pool = new YgSQLConnectionPool(null, options, 1, false);
		List<String> failures = new ArrayList<>();
		int successfulQueries = 0;
		boolean failureObserved = false;
		boolean recoveredAfterFailure = false;

		System.out.printf("YugabyteDB test started. Primary=%s:%d, additionalEndpoints=%s, iterations=%d%n",
				settings.host(), settings.port(), display(settings.additionalEndpoints()), settings.iterations());

		try {
			for (int attempt = 1; attempt <= settings.iterations(); attempt++) {
				Connection connection = null;
				try {
					connection = borrow(pool, settings.borrowTimeoutSeconds());
					try (Statement statement = connection.createStatement();
							ResultSet result = statement.executeQuery(NODE_QUERY)) {
						
						result.next();
						String node = result.getString("server_address") + ":" + result.getInt("server_port");
						System.out.printf("[%s] attempt=%d SUCCESS node=%s database=%s%n", LocalDateTime.now(),
								attempt, node, result.getString("database_name"));
						successfulQueries++;
						if (failureObserved) {
							recoveredAfterFailure = true;
						}
					}
				} catch (Exception exception) {
					failureObserved = true;
					recoveredAfterFailure = false;
					String failure = "attempt=" + attempt + " " + exception.getClass().getSimpleName() + ": "
							+ exception.getMessage();
					failures.add(failure);
					System.err.printf("[%s] %s%n", LocalDateTime.now(), failure);
				} finally {
					pool.releaseConnection(connection);
				}

				if (attempt < settings.iterations() && settings.delayMillis() > 0) {
					Thread.sleep(settings.delayMillis());
				}
			}
		} finally {
			pool.getAvailableConnections().values().forEach(connection -> {
				try {
					connection.close();
				} catch (Exception ignored) {
					// Test cleanup must not hide the connection/failover result.
				}
			});
			pool.getAvailableConnections().clear();
		}

		System.out.printf("YugabyteDB test finished. successful=%d, failed=%d, recoveredAfterFailure=%s%n",
				successfulQueries, failures.size(), recoveredAfterFailure);
		assertTrue(successfulQueries > 0, "No query succeeded. Failures: " + failures);
		if (failureObserved) {
			assertTrue(recoveredAfterFailure, "A connection failure occurred but no later request recovered. Failures: "
					+ failures);
		}
	}

	private static Connection borrow(YgSQLConnectionPool pool, int timeoutSeconds) throws Exception {
		CountDownLatch completed = new CountDownLatch(1);
		AtomicReference<Connection> connection = new AtomicReference<>();
		AtomicReference<Throwable> failure = new AtomicReference<>();

		pool.getConnection(result -> {
		
			if (result.succeeded()) {
				connection.set(result.result());
			} else {
				failure.set(result.cause());
			}
			completed.countDown();
		});

		if (!completed.await(timeoutSeconds, TimeUnit.SECONDS)) {
			fail("Timed out while borrowing a connection from the pool after " + timeoutSeconds + " seconds.");
		}
		if (failure.get() != null) {
			throw new IllegalStateException("Could not borrow a YugabyteDB connection", failure.get());
		}
		return connection.get();
	}

	private static String setting(String propertyName, String environmentName, String defaultValue) {
		String value = System.getProperty(propertyName);
		if (value == null || value.isBlank()) {
			value = System.getenv(environmentName);
		}
		return value == null || value.isBlank() ? defaultValue : value.trim();
	}

	private static int integerSetting(String propertyName, String environmentName, int defaultValue) {
		return Integer.parseInt(setting(propertyName, environmentName, Integer.toString(defaultValue)));
	}

	private static String display(String value) {
		return value == null || value.isBlank() ? "(none)" : value;
	}

	private record TestSettings(String host, int port, String database, String user, String password,
			String additionalEndpoints, int connectTimeoutSeconds, int socketTimeoutSeconds, int borrowTimeoutSeconds,
			int iterations, long delayMillis) {

		private static TestSettings fromSystem() {
			return new TestSettings(setting("yb.host", "YB_TEST_HOST", "localhost"),
					integerSetting("yb.port", "YB_TEST_PORT", 5433),
					setting("yb.database", "YB_TEST_DATABASE", "yugabyte"),
					setting("yb.user", "YB_TEST_USER", "yugabyte"),
					setting("yb.password", "YB_TEST_PASSWORD", null),
					setting("yb.additionalEndpoints", "YB_TEST_ADDITIONAL_ENDPOINTS", ""),
					integerSetting("yb.connectTimeout", "YB_TEST_CONNECT_TIMEOUT", 10),
					integerSetting("yb.socketTimeout", "YB_TEST_SOCKET_TIMEOUT", 15),
					integerSetting("yb.borrowTimeout", "YB_TEST_BORROW_TIMEOUT", 20),
					integerSetting("yb.iterations", "YB_TEST_ITERATIONS", 30),
					Long.parseLong(setting("yb.delayMillis", "YB_TEST_DELAY_MILLIS", "1000")));
		}
	}
}
