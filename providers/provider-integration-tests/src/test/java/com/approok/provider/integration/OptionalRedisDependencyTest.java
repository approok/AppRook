package com.approok.provider.integration;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import com.approok.provider.DataSourceProviderBuilder;
import com.approok.provider.core.keyvalue.KeyValueConnectionOptions;
import com.approok.provider.core.sql.types.ConnectionType;

/**
 * Checks how the optional Redis integration is loaded by provider builders.
 */
class OptionalRedisDependencyTest {

    /** Creates the optional Redis dependency test fixture. */
    OptionalRedisDependencyTest() {
    }

    /**
     * Verifies that the builder reports the missing optional module for either server.
     *
     * @param type the requested key-value provider
     * @throws Exception if the isolated class loader or builder fails to initialize
     */
    @ParameterizedTest
    @EnumSource(value = ConnectionType.class, names = {"Redis", "Valkey"})
    void downstreamBuilderDoesNotLinkTheRedisDriverUntilSelected(ConnectionType type) throws Exception {
        assertThrows(ClassNotFoundException.class, () -> Class.forName("io.lettuce.core.RedisClient"));
        assertThrows(ClassNotFoundException.class, () -> Class.forName("com.approok.provider.redis.RedisKeyValueProvider"));
        var builder = DataSourceProviderBuilder.keyValueProvider()
                .setConnectionType(type)
                .setConnectionOptions(new KeyValueConnectionOptions("127.0.0.1", 6379, null, null, false,
                        Duration.ofSeconds(1)));
        var result = TransactionContract.await(builder::build);
        assertTrue(result.failed());
        assertInstanceOf(IllegalStateException.class, result.cause());
        assertTrue(result.cause().getMessage().contains("provider-redis"));
    }
}
