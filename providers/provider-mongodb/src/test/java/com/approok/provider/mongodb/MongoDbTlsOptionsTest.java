package com.approok.provider.mongodb;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import com.approok.core.async.AsyncResult;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.mongodb.client.MongoClient;
import com.mongodb.client.internal.MongoClientImpl;
import com.mongodb.connection.ClusterConnectionMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MongoDbTlsOptionsTest {
    private enum Input { SETTERS, JSON }
    private enum Path { DIRECT, CALLBACK, INIT }

    // The order of the two members is significant for both the setters and the wire format.
    private static Stream<Arguments> validOptions() {
        return Stream.of(Input.values()).flatMap(input -> Stream.of(Path.values()).flatMap(path -> Stream.of(
                Arguments.of(input, path, "{}", false),
                Arguments.of(input, path, "{\"tls\":true}", true),
                Arguments.of(input, path, "{\"ssl\":true}", true),
                Arguments.of(input, path, "{\"tls\":false}", false),
                Arguments.of(input, path, "{\"ssl\":false}", false),
                Arguments.of(input, path, "{\"tls\":true,\"ssl\":true}", true),
                Arguments.of(input, path, "{\"ssl\":true,\"tls\":true}", true),
                Arguments.of(input, path, "{\"tls\":false,\"ssl\":false}", false),
                Arguments.of(input, path, "{\"ssl\":false,\"tls\":false}", false))));
    }

    private static Stream<Arguments> conflictingOptions() {
        return Stream.of(Input.values()).flatMap(input -> Stream.of(Path.values()).flatMap(path -> Stream.of(
                Arguments.of(input, path, "{\"tls\":true,\"ssl\":false}"),
                Arguments.of(input, path, "{\"ssl\":false,\"tls\":true}"),
                Arguments.of(input, path, "{\"tls\":false,\"ssl\":true}"),
                Arguments.of(input, path, "{\"ssl\":true,\"tls\":false}"))));
    }

    private static MongoDbConnectionOptions options(Input input, String flags) {
        if (input == Input.JSON) {
            return Json.decodeValue(flags, MongoDbConnectionOptions.class);
        }
        var values = new JsonObject(flags);
        var options = new MongoDbConnectionOptions();
        for (String key : values.fieldNames()) {
            switch (key) {
                case "tls" -> options.setTls(values.getBoolean(key));
                case "ssl" -> options.setSsl(values.getBoolean(key));
                default -> throw new AssertionError(key);
            }
        }
        return options;
    }

    private static MongoDbConnectionPool pool(MongoDbConnectionOptions options) {
        // Load-balanced mode has no background server monitor. Never run a database command.
        options.setHosts(List.of("127.0.0.1:1"));
        options.setLoadBalanced(true);
        options.setMinPoolSize(0);
        return new MongoDbConnectionPool().setConnectionOptions(options);
    }

    private static AsyncResult<MongoClient> callback(MongoDbConnectionPool pool) {
        var calls = new ArrayList<AsyncResult<MongoClient>>();
        pool.getConnection(calls::add);
        assertEquals(1, calls.size());
        return calls.getFirst();
    }

    private static void assertDriverTls(MongoClient client, boolean expected) {
        // MongoClient's public interface does not expose the settings built by the pool.
        var settings = assertInstanceOf(MongoClientImpl.class, client).getSettings();
        assertEquals(ClusterConnectionMode.LOAD_BALANCED, settings.getClusterSettings().getMode());
        assertFalse(settings.getSslSettings().isInvalidHostNameAllowed());
        assertEquals(expected, settings.getSslSettings().isEnabled(), "TLS in driver settings");
    }

    @ParameterizedTest(name = "{0} {1} {2}")
    @MethodSource("validOptions")
    void acceptsMissingSingleAndMatchingFlags(Input input, Path path, String flags, boolean expected) throws Exception {
        try (var pool = pool(options(input, flags))) {
            switch (path) {
                case DIRECT -> {
                    try (var client = pool.createConnection()) {
                        assertDriverTls(client, expected);
                    }
                }
                case CALLBACK -> {
                    var result = callback(pool);
                    assertTrue(result.succeeded(), () -> String.valueOf(result.cause()));
                    assertDriverTls(result.result(), expected);
                    assertSame(result.result(), pool.mMongoClient);
                }
                case INIT -> {
                    pool.initConnections();
                    assertNotNull(pool.mMongoClient);
                    assertDriverTls(pool.mMongoClient, expected);
                    assertSame(pool.mMongoClient, callback(pool).result());
                }
            }
        }
    }

    @ParameterizedTest(name = "{0} {1} {2}")
    @MethodSource("conflictingOptions")
    void rejectsExplicitDisagreementWithoutPublishingAClient(Input input, Path path, String flags) {
        try (var pool = pool(options(input, flags))) {
            switch (path) {
                case DIRECT -> assertThrows(IllegalArgumentException.class, () -> {
                    try (var unexpected = pool.createConnection()) {
                        // Close even an incorrectly accepted client on the failing baseline.
                    }
                });
                case CALLBACK -> {
                    var result = callback(pool);
                    assertTrue(result.failed(), "Conflicting flags must fail acquisition");
                    assertNull(result.result());
                    assertInstanceOf(IllegalArgumentException.class, result.cause());
                }
                case INIT -> assertThrows(IllegalArgumentException.class, pool::initConnections);
            }
            assertNull(pool.mMongoClient, "An invalid configuration must leave the shared pool empty");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"tls\":true}", "{\"ssl\":true}", "{\"tls\":false}", "{\"ssl\":false}"})
    void appRookJsonRoundTripKeepsSingleFlagUsable(String flags) throws Exception {
        var original = options(Input.JSON, flags);
        String encoded = Json.encode(original);
        var decoded = Json.decodeValue(encoded, MongoDbConnectionOptions.class);
        try (var pool = pool(decoded); var client = pool.createConnection()) {
            assertDriverTls(client, flags.contains("true"));
        }
    }

    @Test
    void replacingAnExplicitValueDoesNotConflictWithItsOwnPreviousValue() throws Exception {
        var options = new MongoDbConnectionOptions();
        options.setTls(false);
        options.setTls(true);
        try (var pool = pool(options); var client = pool.createConnection()) {
            assertDriverTls(client, true);
        }
    }
}
