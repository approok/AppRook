package com.approok.provider;

import static com.approok.provider.EmbeddedDataSourceTest.success;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.Statement;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.zip.GZIPInputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.approok.core.json.JsonObject;
import com.approok.provider.bigquery.BigQueryConnectionOptions;
import com.approok.provider.bigquery.BigQueryConnectionPool;
import com.approok.provider.bigquery.BigQueryProvider;
import com.approok.provider.core.sql.QueryParameter;
import com.approok.provider.core.sql.QueryResult;
import com.approok.provider.core.sql.SQLProvider;
import com.approok.provider.core.sql.types.ConnectionType;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/** Uses the actual Google driver against a deterministic loopback Jobs API fixture. */
@Timeout(35)
class BigQueryProviderTest {
    private static final String URL = "jdbc:bigquery://https://www.googleapis.com/bigquery/v2:443";

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void builderUsesConfiguredPropertiesAndPaginatesWithoutAProbeJob(boolean preInitialize) throws Exception {
        try (var api = new QueryApi()) {
            String config = """
                    {
                      "url": "%s",
                      "properties": {
                        "ProjectId": "fixture-project",
                        "DefaultDataset": "fixture-project:analytics",
                        "Location": "EU",
                        "OAuthType": 2,
                        "OAuthAccessToken": "test-only-token",
                        "EndpointOverrides": "BIGQUERY=http://127.0.0.1:%d",
                        "EnableDiagnosticTelemetry": false,
                        "EnableSession": false,
                        "RequestReason": "a=b; plus + percent %%",
                        "UseQueryCache": false,
                        "AllowLargeResults": false,
                        "MaximumBytesBilled": 10485760,
                        "HttpConnectTimeout": 5000,
                        "HttpReadTimeout": 5000
                      }
                    }
                    """.formatted(URL, api.port());
            var options = BigQueryConnectionOptions.fromJson(new JsonObject(config));
            try (var pool = new BigQueryConnectionPool(null, options, 1, preInitialize)) {
                SQLProvider provider = success(DataSourceProviderBuilder.sqlProvider()
                        .setConnectionType(ConnectionType.BigQuery).setSqlConnectionPool(pool)::build);
                assertInstanceOf(BigQueryProvider.class, provider);
                assertEquals(preInitialize ? 1 : 0, pool.getAvailableConnections().size());
                assertTrue(api.requests.isEmpty());

                for (int offset : new int[]{0, 1}) {
                    String sql = "SELECT name FROM items WHERE id >= ? ORDER BY id";
                    String expected = sql + "\nLIMIT 1 OFFSET " + offset;
                    QueryResult page = success(handler -> provider.executeQuery(
                            sql, offset, 1, QueryParameter.create().addInt(7), handler));
                    assertEquals("example", page.toJsonArray().getFirst().getString("name"));
                    Request dryRun = api.next();
                    assertEquals("/bigquery/v2/projects/fixture-project/jobs", dryRun.path());
                    JsonObject preparation = dryRun.body().getJsonObject("configuration");
                    assertEquals(true, preparation.getBoolean("dryRun"));
                    assertEquals(expected, preparation.getJsonObject("query").getString("query"));
                    Request request = api.next();
                    assertEquals("/bigquery/v2/projects/fixture-project/queries", request.path());
                    assertEquals("Bearer test-only-token", request.authorization());
                    assertEquals("a=b; plus + percent %", request.reason());
                    JsonObject body = request.body();
                    assertEquals(expected, body.getString("query"));
                    assertEquals("EU", body.getString("location"));
                    assertEquals(false, body.getBoolean("useQueryCache"));
                    assertEquals("10485760", body.getValue("maximumBytesBilled").toString());
                    assertEquals("analytics", body.getJsonObject("defaultDataset").getString("datasetId"));
                    var parameter = body.getJsonArray("queryParameters").getJsonObject(0);
                    assertEquals("INT64", parameter.getJsonObject("parameterType").getString("type"));
                    assertEquals("7", parameter.getJsonObject("parameterValue").getString("value"));
                }
                assertEquals(1, pool.getAvailableConnections().size());
                assertEquals(0, pool.getAllocatedConnectionCount());
                assertTrue(api.requests.isEmpty());
            }
        }
    }

    @Test
    void statementsAndResultSetsKeepTheCredentialFreeConnection() throws Exception {
        try (var api = new QueryApi()) {
            var options = BigQueryConnectionOptions.fromJson(new JsonObject().put("url", URL)
                    .put("properties", new JsonObject().put("ProjectId", "fixture-project")
                            .put("OAuthType", 2).put("OAuthAccessToken", "fixture-secret-token")
                            .put("EndpointOverrides", "BIGQUERY=http://127.0.0.1:" + api.port())
                            .put("EnableDiagnosticTelemetry", false)));
            try (var pool = new BigQueryConnectionPool(null, options, 1, true);
                 Connection direct = pool.createConnection()) {
                SQLProvider provider = success(DataSourceProviderBuilder.sqlProvider()
                        .setConnectionType(ConnectionType.BigQuery).setSqlConnectionPool(pool)::build);
                try (Connection lease = success(provider::getConnection)) {
                    for (Connection connection : new Connection[]{direct, lease, lease.unwrap(Connection.class)}) {
                        try (Statement statement = connection.createStatement();
                             var rows = statement.executeQuery("SELECT 'example' AS name")) {
                            assertSame(connection, statement.getConnection());
                            assertEquals(URL, statement.unwrap(Statement.class).getConnection().getMetaData().getURL());
                            assertTrue(rows.next());
                            assertEquals(URL, rows.getStatement().getConnection().getMetaData().getURL());
                        }
                        try (var statement = connection.prepareStatement("SELECT 'example' AS name")) {
                            assertEquals(URL, statement.getConnection().getMetaData().getURL());
                        }
                    }
                }
            }
        }
    }

    @Test
    void reportsInvalidJsonBeforeAnyConnectionCanOpen() {
        assertThrows(IllegalArgumentException.class, () -> BigQueryConnectionOptions.fromJson(
                new JsonObject().put("url", "jdbc:postgresql://unused")));
        assertThrows(IllegalArgumentException.class, () -> BigQueryConnectionOptions.fromJson(
                new JsonObject().put("url", URL).put("properties", "invalid")));
        assertThrows(IllegalArgumentException.class, () -> BigQueryConnectionOptions.fromJson(
                new JsonObject().put("url", URL).put("properties", new JsonObject().put("Invalid;Key", "x"))));
        assertThrows(IllegalArgumentException.class, () -> BigQueryConnectionOptions.fromJson(
                new JsonObject().put("url", URL).put("properties", new JsonObject().put("ProjectId", new JsonObject()))));
    }

    @Test
    void rejectsCaseInsensitiveDuplicatesBeforeBuildingEvenWithoutPrefill() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> BigQueryConnectionOptions.fromJson(new JsonObject()
                .put("url", URL + ";EnableDiagnosticTelemetry=true")
                .put("properties", new JsonObject().put("enableDiagnosticTelemetry", false))));
        assertThrows(IllegalArgumentException.class, () -> BigQueryConnectionOptions.fromJson(new JsonObject()
                .put("url", URL + ";oauthType=3;OAuthType=2")));
        assertThrows(IllegalArgumentException.class, () -> BigQueryConnectionOptions.fromJson(new JsonObject()
                .put("url", URL).put("properties", new JsonObject().put("ProjectId", "first").put("projectId", "second"))));

        var options = new BigQueryConnectionOptions(URL + ";ProjectId=first");
        var properties = new java.util.Properties();
        properties.setProperty("PROJECTID", "second");
        options.setConfigurationProperties(properties);
        try (var pool = new BigQueryConnectionPool(null, options, 1, false)) {
            var builder = DataSourceProviderBuilder.sqlProvider().setConnectionType(ConnectionType.BigQuery)
                    .setSqlConnectionPool(pool);
            var rejected = EmbeddedDataSourceTest.<SQLProvider>await(builder::build);
            assertInstanceOf(IllegalArgumentException.class, rejected.cause());
            assertTrue(rejected.cause().getMessage().contains("Duplicate BigQuery property"));
        }
    }

    @Test
    void metadataExposesOnlyTheEndpointThroughRawAndPooledConnections() throws Exception {
        String credentialUrl = "jdbc:bigquery://https://demo:fixture-auth@www.googleapis.com/bigquery/v2:443?key=fixture-key";
        var options = BigQueryConnectionOptions.fromJson(new JsonObject().put("url", credentialUrl)
                .put("properties", new JsonObject().put("ProjectId", "fixture-project")
                        .put("OAuthType", 2).put("OAuthAccessToken", "fixture-secret-token")
                        .put("EnableDiagnosticTelemetry", false)));
        try (var pool = new BigQueryConnectionPool(null, options, 1, true);
             Connection direct = pool.createConnection()) {
            SQLProvider provider = success(DataSourceProviderBuilder.sqlProvider()
                    .setConnectionType(ConnectionType.BigQuery).setSqlConnectionPool(pool)::build);
            try (Connection lease = success(provider::getConnection)) {
                for (Connection connection : new Connection[]{direct, lease}) {
                    DatabaseMetaData metadata = connection.getMetaData();
                    assertEquals(URL, metadata.getURL());
                    assertSame(connection, metadata.getConnection());
                    assertEquals(URL, metadata.unwrap(DatabaseMetaData.class).getURL());
                    assertEquals(URL, connection.unwrap(Connection.class).getMetaData().getURL());
                    assertTrue(metadata.getDatabaseProductName().contains("BigQuery"));
                }
            }
        }
    }

    @Test
    void builderReportsDriverConfigurationFailure() throws Exception {
        var options = BigQueryConnectionOptions.fromJson(new JsonObject().put("url", URL)
                .put("properties", new JsonObject().put("ProjectId", "fixture-project")
                        .put("OAuthType", "invalid").put("EnableDiagnosticTelemetry", false)));
        try (var pool = new BigQueryConnectionPool(null, options, 1, true)) {
            var builder = DataSourceProviderBuilder.sqlProvider().setConnectionType(ConnectionType.BigQuery)
                    .setSqlConnectionPool(pool);
            assertTrue(EmbeddedDataSourceTest.<SQLProvider>await(builder::build).failed());
            assertTrue(pool.getAvailableConnections().isEmpty());
        }
    }

    @Test
    void driverLoadCanRetryAfterTheConfiguredJarPathIsRestored(@TempDir Path files) throws Exception {
        Path output = files.resolve("driver-recovery.log");
        String configuredJar = System.getProperty("approok.bigquery.jdbc.jar");
        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        Path args = files.resolve("java.args");
        Files.writeString(args, "-cp\n" + quotedJavaArg(System.getProperty("java.class.path")) + "\n"
                + quotedJavaArg("-Dapprook.bigquery.jdbc.jar=" + files.resolve("missing.jar")) + "\n"
                + DriverLoadRecoveryProbe.class.getName() + "\n" + quotedJavaArg(configuredJar) + "\n");
        Process probe = new ProcessBuilder(java.toString(), "@" + args)
                .redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            assertTrue(probe.waitFor(25, TimeUnit.SECONDS), "Driver recovery probe timed out");
            assertEquals(0, probe.exitValue(), Files.readString(output));
        } finally {
            if (probe.isAlive()) probe.destroyForcibly().waitFor();
        }
        assertTrue(Files.isRegularFile(Path.of(configuredJar)));
    }

    private static String quotedJavaArg(String argument) {
        return Character.toString(34) + argument.replace((char) 92, '/') + Character.toString(34);
    }

    public static final class DriverLoadRecoveryProbe {
        public static void main(String[] args) throws Exception {
            var options = BigQueryConnectionOptions.fromJson(new JsonObject().put("url", URL)
                    .put("properties", new JsonObject().put("ProjectId", "fixture-project")
                            .put("OAuthType", 2).put("OAuthAccessToken", "fixture-token")
                            .put("EnableDiagnosticTelemetry", false)));
            try (var pool = new BigQueryConnectionPool(null, options, 1, true)) {
                var builder = DataSourceProviderBuilder.sqlProvider().setConnectionType(ConnectionType.BigQuery)
                        .setSqlConnectionPool(pool);
                assertTrue(EmbeddedDataSourceTest.<SQLProvider>await(builder::build).failed());
                assertTrue(pool.getAvailableConnections().isEmpty());
            }
            System.setProperty("approok.bigquery.jdbc.jar", args[0]);
            try (var pool = new BigQueryConnectionPool(null, options, 1, true)) {
                var builder = DataSourceProviderBuilder.sqlProvider().setConnectionType(ConnectionType.BigQuery)
                        .setSqlConnectionPool(pool);
                var recovered = EmbeddedDataSourceTest.<SQLProvider>await(builder::build);
                if (recovered.failed()) {
                    throw new AssertionError("Driver failed after the configured JAR path was restored", recovered.cause());
                }
                try (Connection connection = success(recovered.result()::getConnection)) {
                    assertTrue(connection.getMetaData().getDatabaseProductName().contains("BigQuery"));
                }
            }
        }
    }

    @Test
    void driverDoesNotLogTheConfiguredAccessTokenWhenOpeningAtFinest() throws Exception {
        String token = "fixture-credential-do-not-log";
        Logger logger = Logger.getLogger("com.google.cloud.bigquery");
        Level originalLevel = logger.getLevel();
        var messages = new LinkedBlockingQueue<String>();
        var capture = new Handler() {
            @Override public void publish(LogRecord record) { messages.add(record.getMessage()); }
            @Override public void flush() {}
            @Override public void close() {}
        };
        logger.setLevel(Level.FINEST);
        logger.addHandler(capture);
        try {
            var options = BigQueryConnectionOptions.fromJson(new JsonObject().put("url", URL)
                    .put("properties", new JsonObject().put("ProjectId", "fixture-project")
                            .put("OAuthType", 2).put("OAuthAccessToken", token)
                            .put("EnableDiagnosticTelemetry", false)));
            try (var pool = new BigQueryConnectionPool(null, options, 1, true)) {
                success(DataSourceProviderBuilder.sqlProvider().setConnectionType(ConnectionType.BigQuery)
                        .setSqlConnectionPool(pool)::build);
            }
            assertFalse(messages.isEmpty(), "The pre-configuration driver logger must be active");
            assertFalse(messages.stream().anyMatch(message -> message.contains(token)),
                    "The access token reached the driver log");
        } finally {
            logger.removeHandler(capture);
            logger.setLevel(originalLevel);
        }
    }

    private record Request(String path, String authorization, String reason, JsonObject body) {}

    private static final class QueryApi implements AutoCloseable {
        private final HttpServer server;
        private final LinkedBlockingQueue<Request> requests = new LinkedBlockingQueue<>();

        QueryApi() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", this::reply);
            server.start();
        }

        int port() {
            return server.getAddress().getPort();
        }

        Request next() throws InterruptedException {
            Request request = requests.poll(5, TimeUnit.SECONDS);
            if (request == null) throw new AssertionError("BigQuery did not send a query request");
            return request;
        }

        private void reply(HttpExchange exchange) throws IOException {
            try (exchange) {
                if (!exchange.getRequestMethod().equals("POST")) {
                    exchange.sendResponseHeaders(405, -1);
                    return;
                }
                String body;
                try (InputStream input = "gzip".equalsIgnoreCase(exchange.getRequestHeaders().getFirst("Content-Encoding"))
                        ? new GZIPInputStream(exchange.getRequestBody()) : exchange.getRequestBody()) {
                    body = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                }
                String path = exchange.getRequestURI().getPath();
                requests.add(new Request(path,
                        exchange.getRequestHeaders().getFirst("Authorization"),
                        exchange.getRequestHeaders().getFirst("x-goog-request-reason"), new JsonObject(body)));
                String response = path.endsWith("/jobs") ? """
                        {
                          "kind":"bigquery#job",
                          "jobReference":{"projectId":"fixture-project","jobId":"dry-run","location":"EU"},
                          "configuration":{"dryRun":true,"query":{"query":"SELECT 1"}},
                          "status":{"state":"DONE"},
                          "statistics":{"query":{
                            "statementType":"SELECT",
                            "undeclaredQueryParameters":[{"parameterType":{"type":"INT64"}}]
                          }}
                        }
                        """ : """
                        {
                          "kind":"bigquery#queryResponse",
                          "jobComplete":true,
                          "statementType":"SELECT",
                          "totalRows":"1",
                          "schema":{"fields":[{"name":"name","type":"STRING","mode":"NULLABLE"}]},
                          "rows":[{"f":[{"v":"example"}]}],
                          "cacheHit":false
                        }
                        """;
                byte[] responseBytes = response.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, responseBytes.length);
                exchange.getResponseBody().write(responseBytes);
            }
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
