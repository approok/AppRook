package provider.test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.provider.DataSourceProviderBuilder;
import com.approok.provider.core.sql.QueryParameter;
import com.approok.provider.core.sql.QueryResult;
import com.approok.provider.core.sql.SQLOperationResult;
import com.approok.provider.core.sql.SQLProvider;
import com.approok.provider.core.sql.SQLUpdateResult;
import com.approok.provider.core.sql.types.ConnectionType;
import com.approok.provider.sqlite.SQLiteConnectionOptions;
import com.approok.provider.sqlite.SQLiteConnectionPool;

/** A serverless example using the standard AppRook builder and a caller-owned file. */
public class SQLiteExample {

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Usage: SQLiteExample <database-file>");
        var options = new SQLiteConnectionOptions().setDatabase(args[0]);
        try (var pool = new SQLiteConnectionPool(null, options, 1, true)) {
            SQLProvider provider = await(DataSourceProviderBuilder.sqlProvider()
                    .setConnectionType(ConnectionType.SQLite)
                    .setSqlConnectionPool(pool)::build);
            SQLiteExample.<SQLOperationResult>await(handler -> provider.executeStatement(
                    "create table if not exists approok_example_notes (id integer primary key, note text not null)",
                    null, handler));
            SQLiteExample.<SQLUpdateResult>await(handler -> provider.withTransaction((transaction, completion) ->
                    transaction.executeUpdate("insert into approok_example_notes (note) values (?)",
                            QueryParameter.of("Hello from AppRook"), result -> {
                                if (result.succeeded()) completion.tryComplete(result.result());
                                else completion.tryFail(result.cause());
                            }), handler));
            QueryResult notes = await(handler -> provider.executeQuery(
                    "select count(*) as total from approok_example_notes", handler));
            System.out.println("Stored notes: " + notes.toJsonArray().getFirst().getInteger("total"));
        }
    }

    private static <T> T await(Consumer<Handler<AsyncResult<T>>> start) throws Exception {
        var result = new CompletableFuture<T>();
        start.accept(reply -> {
            if (reply.succeeded()) result.complete(reply.result());
            else result.completeExceptionally(reply.cause());
        });
        return result.get(10, TimeUnit.SECONDS);
    }
}
