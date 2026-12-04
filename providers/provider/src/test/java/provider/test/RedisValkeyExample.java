package provider.test;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.provider.DataSourceProviderBuilder;
import com.approok.provider.core.keyvalue.KeyValueConnectionOptions;
import com.approok.provider.core.keyvalue.KeyValueProvider;
import com.approok.provider.core.sql.types.ConnectionType;

/** Claims an expiring idempotency key on a local Redis or Valkey endpoint. */
public class RedisValkeyExample {

    public static void main(String[] args) throws Exception {
        if (args.length != 3) throw new IllegalArgumentException("Usage: RedisValkeyExample <Redis|Valkey> <port> <key>");
        var options = new KeyValueConnectionOptions("127.0.0.1", Integer.parseInt(args[1]), null,
                System.getenv("APPROOK_KV_PASSWORD"), false, Duration.ofSeconds(3));
        KeyValueProvider provider = await(DataSourceProviderBuilder.keyValueProvider()
                .setConnectionType(ConnectionType.valueOf(args[0])).setConnectionOptions(options)::build);
        try {
            boolean accepted = RedisValkeyExample.<Boolean>await(handler ->
                    provider.putIfAbsent(args[2], "accepted", Duration.ofSeconds(15), handler));
            Optional<String> state = await(handler -> provider.get(args[2], handler));
            System.out.println("Claim accepted: " + accepted);
            System.out.println("Stored state: " + state.orElse("expired"));
        } finally {
            await(provider::close);
        }
    }

    private static <T> T await(Consumer<Handler<AsyncResult<T>>> start) throws Exception {
        var result = new CompletableFuture<T>();
        start.accept(reply -> {
            if (reply.succeeded()) result.complete(reply.result());
            else result.completeExceptionally(reply.cause());
        });
        return result.get(8, TimeUnit.SECONDS);
    }
}
