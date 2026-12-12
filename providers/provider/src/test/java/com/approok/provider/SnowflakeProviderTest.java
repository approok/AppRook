package com.approok.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.zip.GZIPInputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.approok.core.json.JsonObject;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.provider.core.sql.QueryParameter;
import com.approok.provider.core.sql.QueryResult;
import com.approok.provider.core.sql.SQLProvider;
import com.approok.provider.core.sql.types.ConnectionType;
import com.approok.provider.snowflake.SnowflakeConnectionOptions;
import com.approok.provider.snowflake.SnowflakeConnectionPool;
import com.approok.provider.snowflake.SnowflakeProvider;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/** Exercises the real Snowflake driver against a loopback HTTP fixture. */
@Timeout(40)
class SnowflakeProviderTest {
    private static final String QUERY =
            "SELECT column1 AS ID FROM VALUES (3), (1), (2) WHERE column1 >= ? ORDER BY ID";

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void usesConfiguredDriverPropertiesForOrderedPages(boolean prefill) throws Exception {
        try (var api = new Endpoint(false)) {
            try (var pool = new SnowflakeConnectionPool(null, api.options(), 1, prefill)) {
                SQLProvider provider = success(builder(pool)::build);
                assertInstanceOf(SnowflakeProvider.class, provider);
                assertEquals(prefill ? 1 : 0, pool.getAvailableConnections().size());

                for (int offset = 0; offset < 2; offset++) {
                    int pageOffset = offset;
                    QueryResult page = success(handler -> provider.executeQuery(
                            QUERY + ";", pageOffset, 1, QueryParameter.create().addInt(1), handler));
                    assertEquals(pageOffset + 1, page.toJsonArray().getFirst().getInteger("ID"));
                    JsonObject request = api.next(api.queries);
                    assertEquals(QUERY + "\nLIMIT 1 OFFSET " + pageOffset, request.getString("sqlText"));
                    var binding = request.getJsonObject("bindings").getJsonObject("1");
                    assertEquals("FIXED", binding.getString("type"));
                    assertEquals("1", binding.getString("value"));
                }

                JsonObject login = api.next(api.logins);
                assertTrue(login.getString("query").contains("warehouse=ANALYTICS_WH"));
                JsonObject credentials = login.getJsonObject("body").getJsonObject("data");
                assertEquals("fixture_user", credentials.getString("LOGIN_NAME"));
                assertEquals("fixture-password", credentials.getString("PASSWORD"));
                assertEquals("fixture-account", credentials.getString("ACCOUNT_NAME"));
                assertTrue(api.logins.isEmpty());
                try (Connection connection = success(pool::getConnection)) {
                    assertFalse(connection.getMetaData().getURL().contains("fixture-password"));
                }
                assertEquals(1, pool.getAvailableConnections().size());
                assertEquals(0, pool.getAllocatedConnectionCount());
            }
            api.next(api.closed);
        }
    }

    @Test
    void explicitCredentialsOverrideCaseInsensitiveProperties() throws Exception {
        try (var api = new Endpoint(false)) {
            var options = api.options();
            var properties = options.getConfigurationProperties();
            properties.remove("user");
            properties.remove("password");
            properties.setProperty("USER", "configured-user");
            properties.setProperty("PASSWORD", "configured-password");
            options.setUser("fixture-explicit-user");
            options.setPassword("fixture-explicit-password");

            try (var pool = new SnowflakeConnectionPool(null, options, 1, true)) {
                success(builder(pool)::build);
                var credentials = api.next(api.logins).getJsonObject("body").getJsonObject("data");
                assertEquals("fixture-explicit-password", credentials.getString("PASSWORD"));
                assertEquals("fixture-explicit-user", credentials.getString("LOGIN_NAME"));
            }
            assertEquals("configured-password", properties.getProperty("PASSWORD"));
            assertEquals("configured-user", properties.getProperty("USER"));
        }
    }

    @Test
    void reportsLoginFailureThroughBuilderWithoutAllocatingALease() throws Exception {
        try (var api = new Endpoint(true);
             var pool = new SnowflakeConnectionPool(null, api.options(), 1, true)) {
            var failure = EmbeddedDataSourceTest.<SQLProvider>await(builder(pool)::build);
            assertTrue(failure.failed());
            assertTrue(failure.cause().getCause().getMessage().contains("Fixture login refused"));
            assertEquals(0, pool.getAllocatedConnectionCount());
            assertTrue(pool.getAvailableConnections().isEmpty());
        }
    }

    @Test
    void supportsProfileUrlsAndRejectsInvalidConfigurationBeforeConnecting() {
        assertEquals("jdbc:snowflake:auto?connectionName=analytics",
                SnowflakeConnectionOptions.fromJson(new JsonObject(
                        "{\"url\":\"jdbc:snowflake:auto?connectionName=analytics\"}")).getConnectionURL());
        assertThrows(IllegalArgumentException.class, () -> SnowflakeConnectionOptions.fromJson(new JsonObject(
                "{\"url\":\"jdbc:snowflake://account.example/not-a-database-path\"}")));
        assertThrows(IllegalArgumentException.class, () -> SnowflakeConnectionOptions.fromJson(new JsonObject(
                "{\"url\":\"jdbc:snowflake://account.example\",\"properties\":{\"role\":\"a\",\"ROLE\":\"b\"}}")));
        assertThrows(IllegalArgumentException.class, () -> SnowflakeConnectionOptions.fromJson(new JsonObject(
                "{\"url\":\"jdbc:snowflake://account.example\",\"properties\":{\"role\":[]}}")));
    }

    private static SQLProviderBuilder builder(SnowflakeConnectionPool pool) {
        return DataSourceProviderBuilder.sqlProvider().setConnectionType(ConnectionType.Snowflake)
                .setSqlConnectionPool(pool);
    }

    private static <T> T success(Consumer<Handler<AsyncResult<T>>> operation) throws Exception {
        AsyncResult<T> result = EmbeddedDataSourceTest.await(operation);
        if (result.failed()) throw new AssertionError("Snowflake operation failed", result.cause());
        return result.result();
    }

    private static final class Endpoint implements AutoCloseable {
        private final HttpServer server;
        private final boolean rejectLogin;
        private final BlockingQueue<JsonObject> logins = new LinkedBlockingQueue<>();
        private final BlockingQueue<JsonObject> queries = new LinkedBlockingQueue<>();
        private final BlockingQueue<JsonObject> closed = new LinkedBlockingQueue<>();

        Endpoint(boolean rejectLogin) throws IOException {
            this.rejectLogin = rejectLogin;
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", this::reply);
            server.start();
        }

        SnowflakeConnectionOptions options() {
            return SnowflakeConnectionOptions.fromJson(new JsonObject("""
                    {"url":"jdbc:snowflake://127.0.0.1:%d",
                     "properties":{
                      "account":"fixture-account","user":"fixture_user","password":"fixture-password",
                      "warehouse":"ANALYTICS_WH","ssl":false,"loginTimeout":5,"maxHttpRetries":1,
                      "CLIENT_TELEMETRY_ENABLED":false,"disablePlatformDetection":true,
                      "JDBC_QUERY_RESULT_FORMAT":"JSON"
                     }}
                    """.formatted(server.getAddress().getPort())));
        }

        JsonObject next(BlockingQueue<JsonObject> requests) throws InterruptedException {
            JsonObject request = requests.poll(5, TimeUnit.SECONDS);
            assertNotNull(request, "The driver did not send the expected request");
            return request;
        }

        private void reply(HttpExchange exchange) throws IOException {
            try (exchange) {
                String path = exchange.getRequestURI().getPath();
                String response;
                switch (path) {
                    case "/session/v1/login-request" -> {
                        logins.add(new JsonObject().put("body", requestBody(exchange))
                                .put("query", exchange.getRequestURI().getRawQuery()));
                        response = rejectLogin ? """
                                {"success":false,"code":390100,"message":"Fixture login refused"}
                                """ : """
                                {"success":true,"data":{"token":"fixture-session","masterToken":"fixture-master",
                                 "masterValidityInSeconds":3600,"serverVersion":"9.0.0","sessionId":"42",
                                 "sessionInfo":{"databaseName":"ANALYTICS","schemaName":"PUBLIC",
                                                "warehouseName":"ANALYTICS_WH","roleName":"ANALYST"},
                                 "parameters":[{"name":"AUTOCOMMIT","value":true},
                                               {"name":"CLIENT_TELEMETRY_ENABLED","value":false}]}}
                                """;
                    }
                    case "/queries/v1/query-request" -> {
                        JsonObject request = requestBody(exchange);
                        queries.add(request);
                        int row = request.getString("sqlText").endsWith("OFFSET 0") ? 1 : 2;
                        response = """
                                {"success":true,"data":{"queryId":"%s","queryResultFormat":"json",
                                 "statementTypeId":4096,"total":1,"returned":1,
                                 "rowtype":[{"name":"ID","type":"fixed","precision":9,"scale":0,
                                             "nullable":false,"length":9,"byteLength":9}],
                                 "rowset":[["%d"]]}}
                                """.formatted(UUID.randomUUID(), row);
                    }
                    case "/session/heartbeat" -> response = "{\"success\":true,\"data\":{}}";
                    case "/session" -> {
                        closed.add(new JsonObject());
                        response = "{\"success\":true,\"data\":{}}";
                    }
                    default -> {
                        exchange.sendResponseHeaders(404, -1);
                        return;
                    }
                }
                byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        }

        private static JsonObject requestBody(HttpExchange exchange) throws IOException {
            try (InputStream body = "gzip".equalsIgnoreCase(exchange.getRequestHeaders().getFirst("Content-Encoding"))
                    ? new GZIPInputStream(exchange.getRequestBody()) : exchange.getRequestBody()) {
                return new JsonObject(new String(body.readAllBytes(), StandardCharsets.UTF_8));
            }
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
