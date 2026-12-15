package com.approok.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import org.junit.jupiter.api.Timeout;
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

/** Runs a bounded, read-only query against an explicitly configured BigQuery project. */
@Timeout(130)
class BigQueryProviderIT {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void builderExecutesBoundOrderedPages(boolean prefill) throws Exception {
        var pool = new BigQueryConnectionPool(null, options(), 1, prefill);
        try (var checks = new CloudPoolClose(pool, 2)) {
            SQLProvider provider = checks.build(DataSourceProviderBuilder.sqlProvider()
                    .setConnectionType(ConnectionType.BigQuery).setSqlConnectionPool(pool));
            assertInstanceOf(BigQueryProvider.class, provider);
            assertEquals(prefill ? 1 : 0, pool.getAvailableConnections().size());
            assertEquals(0, pool.getAllocatedConnectionCount());

            String sql = "SELECT id FROM UNNEST([3, 1, 2]) AS id WHERE id >= ? ORDER BY id";
            for (int offset : new int[]{0, 1}) {
                QueryResult page = checks.query(handler -> provider.executeQuery(
                        sql, offset, 1, QueryParameter.create().addLong(2L), handler));
                var rows = page.toJsonArray();
                assertEquals(1, rows.size());
                assertEquals(2L + offset, rows.getFirst().getLong("id"));
                assertEquals(1, pool.getAvailableConnections().size());
                assertEquals(0, pool.getAllocatedConnectionCount());
            }
        }
        System.out.printf("BigQuery live smoke passed (prefill=%s, page IDs=2,3, pool closed)%n", prefill);
    }

    private static BigQueryConnectionOptions options() {
        String project = System.getenv("APPROOK_IT_BIGQUERY_PROJECT");
        String location = System.getenv("APPROOK_IT_BIGQUERY_LOCATION");
        String credentials = System.getenv("GOOGLE_APPLICATION_CREDENTIALS");
        assertTrue(project != null && project.matches("[a-z][a-z0-9-]{4,28}[a-z0-9]"),
                "Supply a valid test project");
        assertTrue(location != null && Set.of("EU", "US").contains(location), "Select a test location");
        assertTrue(credentials != null && !credentials.isBlank(), "Explicit credentials are required");
        Path adc = Path.of(credentials);
        assertTrue(adc.isAbsolute() && Files.isRegularFile(adc) && Files.isReadable(adc),
                "Supply a readable credentials file");
        return BigQueryConnectionOptions.fromJson(new JsonObject()
                .put("url", "jdbc:bigquery://https://www.googleapis.com/bigquery/v2:443")
                .put("properties", new JsonObject()
                        .put("ProjectId", project).put("Location", location).put("OAuthType", 3)
                        .put("UseQueryCache", false).put("MaximumBytesBilled", 10485760)
                        .put("EnableSession", false).put("AllowLargeResults", false)
                        .put("EnableDiagnosticTelemetry", false)
                        .put("HttpConnectTimeout", 5000).put("HttpReadTimeout", 15000)));
    }
}
