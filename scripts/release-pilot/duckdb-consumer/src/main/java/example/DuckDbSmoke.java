package example;

import java.nio.charset.StandardCharsets;

import com.approok.core.json.JsonObject;
import com.approok.provider.duckdb.DuckDbConnectionOptions;
import com.approok.provider.duckdb.DuckDbConnectionPool;

/** Checks that the published DuckDB adapter and its transitive dependencies can run a query. */
public final class DuckDbSmoke {
    private DuckDbSmoke() {
    }

    public static void main(String[] args) throws Exception {
        JsonObject settings;
        try (var input = DuckDbSmoke.class.getResourceAsStream("/duckdb.json")) {
            if (input == null) {
                throw new IllegalStateException("Missing duckdb.json");
            }
            settings = new JsonObject(new String(input.readAllBytes(), StandardCharsets.UTF_8));
        }
        var options = new DuckDbConnectionOptions(settings.getString("url"));
        try (var pool = new DuckDbConnectionPool(null, options, settings.getInteger("poolSize"), false);
                var connection = pool.createConnection();
                var statement = connection.createStatement();
                var result = statement.executeQuery("SELECT 42")) {
            if (!result.next() || result.getInt(1) != 42) {
                throw new IllegalStateException("DuckDB returned an unexpected result");
            }
        }
        System.out.println("AppRook DuckDB consumer returned 42");
    }
}
