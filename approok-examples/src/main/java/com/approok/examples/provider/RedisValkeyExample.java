package com.approok.examples.provider;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

import com.approok.examples.support.ExampleSupport;
import com.approok.provider.core.keyvalue.KeyValueConnectionOptions;
import com.approok.provider.core.keyvalue.KeyValueProvider;
import com.approok.provider.redis.RedisKeyValueProvider;

/**
 * Uses the AppRook Redis adapter with a local Redis or Valkey server to claim a temporary key.
 * The first conditional write wins, its value survives a second claim, and the original TTL
 * releases the key.
 */
public final class RedisValkeyExample {

    private static final String CONFIG = "/examples/provider/redis-valkey.json";
    private static final Duration CLAIM_TTL = Duration.ofSeconds(3);
    private static final Duration RETRY_TTL = Duration.ofSeconds(30);

    private RedisValkeyExample() {
    }

    /**
     * Opens a standalone connection, claims a unique key with {@link KeyValueProvider#putIfAbsent},
     * and polls {@link KeyValueProvider#get} on the launcher thread to observe expiration.
     *
     * @param args empty for bundled settings, or {@code -c --f <path>} to select a JSON file
     * @throws Exception if configuration, communication, verification or connection cleanup fails
     */
    public static void main(String[] args) throws Exception {
        var settings = ExampleSupport.readConfig(CONFIG, args);
        var options = new KeyValueConnectionOptions("127.0.0.1", settings.getInteger("port", 6379),
                System.getenv("APPROOK_KV_USERNAME"), System.getenv("APPROOK_KV_PASSWORD"),
                false, Duration.ofSeconds(2));
        KeyValueProvider provider = ExampleSupport.await(reply -> RedisKeyValueProvider.open(options, null, reply));
        try (AutoCloseable closeConnection = () -> ExampleSupport.<Void>await(provider::close)) {
            String key = "approok:example:claim:" + UUID.randomUUID();
            String firstValue = "first claimant";
            long writeStarted = System.nanoTime();
            boolean first = ExampleSupport.<Boolean>await(reply ->
                    provider.putIfAbsent(key, firstValue, CLAIM_TTL, reply));
            if (!first) {
                throw new IllegalStateException("The first putIfAbsent failed for a fresh key");
            }
            long writeConfirmed = System.nanoTime();

            boolean second = ExampleSupport.<Boolean>await(reply ->
                    provider.putIfAbsent(key, "second claimant", RETRY_TTL, reply));
            if (second) {
                throw new IllegalStateException("The second putIfAbsent unexpectedly acquired the key");
            }
            if (!read(provider, key).equals(Optional.of(firstValue))) {
                throw new IllegalStateException("The key does not contain the first claimant's value");
            }
            System.out.println("First putIfAbsent accepted, second rejected, and first value preserved.");

            verifyExpiration(provider, key, writeStarted, writeConfirmed);
            System.out.println("Key expired after its original three-second TTL and get returned empty.");
        }
    }

    private static Optional<String> read(KeyValueProvider provider, String key) throws Exception {
        return ExampleSupport.await(reply -> provider.get(key, reply));
    }

    private static void verifyExpiration(KeyValueProvider provider, String key, long writeStarted, long writeConfirmed)
            throws Exception {
        // Allow for server clock granularity, network latency and polling.
        long earliestExpiry = writeStarted + CLAIM_TTL.minusMillis(100).toNanos();
        long deadline = writeConfirmed + CLAIM_TTL.plusSeconds(2).toNanos();
        while (System.nanoTime() - deadline < 0) {
            if (read(provider, key).isEmpty()) {
                if (System.nanoTime() - earliestExpiry < 0) {
                    throw new IllegalStateException("The key disappeared before its original TTL");
                }
                return;
            }
            Thread.sleep(Duration.ofMillis(50));
        }
        throw new IllegalStateException("The key stayed readable past its original TTL");
    }
}
