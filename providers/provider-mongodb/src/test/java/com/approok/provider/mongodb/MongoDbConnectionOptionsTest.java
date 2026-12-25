package com.approok.provider.mongodb;

import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MongoDbConnectionOptionsTest {
    @Test
    void acceptsOneReplicaHostWithAnExplicitPort() {
        var options = new MongoDbConnectionOptions();
        String endpoint = "replica.example.invalid:27018";

        assertSame(options, options.addHost(endpoint, "fixture", ""));
        assertEquals(List.of(endpoint), options.getHosts());
    }

    @Test
    void appendsReplicaHostsInOrder() {
        var options = new MongoDbConnectionOptions();
        String first = "first.example.invalid:27017";
        String second = "second.example.invalid:27018";
        String third = "third.example.invalid:27019";

        assertSame(options, options.addHost(first, null, null)
                .addHost(second, null, null)
                .addHost(third, null, null));
        assertEquals(List.of(first, second, third), options.getHosts());
    }

    @Test
    void appendsToAnExistingReplicaList() {
        String first = "first.example.invalid:27017";
        String second = "second.example.invalid:27018";
        String third = "third.example.invalid:27019";
        var hosts = new ArrayList<>(List.of(first, second));
        var options = new MongoDbConnectionOptions().setHosts(hosts);

        options.addHost(third, null, null);

        assertEquals(List.of(first, second, third), options.getHosts());
        assertSame(hosts, options.getHosts());
    }

    @Test
    void appendsToAnUnmodifiableReplicaList() {
        String first = "first.example.invalid:27017";
        String second = "second.example.invalid:27018";
        String third = "third.example.invalid:27019";
        var options = new MongoDbConnectionOptions().setHosts(List.of(first, second));

        options.addHost(third, null, null);

        assertEquals(List.of(first, second, third), options.getHosts());
    }

    @Test
    void keepsTheSingleHostAndPortWhenAddingAReplicaHost() {
        String endpoint = "replica.example.invalid:27018";
        var options = new MongoDbConnectionOptions().setHost("single.example.invalid").setPort(27017);

        options.addHost(endpoint, null, null);

        assertEquals("single.example.invalid", options.getHost());
        assertEquals(27017, options.getPort());
        assertEquals(List.of(endpoint), options.getHosts());
    }

    @Test
    void preservesConnectionOptionsAndUsesTheLastCredentials() {
        var options = new MongoDbConnectionOptions();
        options.addHost("first.example.invalid:27017", "first-user", "first-password");
        var properties = new Properties();
        properties.setProperty("fixture", "value");
        options.mConnectionOptions.add(properties);

        options.addHost("second.example.invalid:27018", "second-user", "second-password");

        assertEquals("second-user", options.getUser());
        assertEquals("second-password", options.getPassword());

        options.addHost("third.example.invalid:27019", null, null);

        assertNull(options.getUser());
        assertNull(options.getPassword());
        assertEquals(List.of(properties), options.mConnectionOptions);
    }

    @Test
    void bothGettersReflectTheSelectedValueAndAllowCorrection() {
        var options = new MongoDbConnectionOptions();
        assertFalse(options.isSsl());
        assertFalse(options.isTls());
        options.setSsl(true);
        assertTrue(options.isTls());
        options.setTls(false);
        assertThrows(IllegalArgumentException.class, options::isSsl);
        assertThrows(IllegalArgumentException.class, options::isTls);
        options.setSsl(false);
        assertFalse(options.isTls());
        assertFalse(options.isSsl());
    }

    @Test
    void jsonPreservesOmittedAndExplicitFalseSettings() {
        var options = new MongoDbConnectionOptions();
        var defaults = new JsonObject(Json.encode(options));
        assertFalse(defaults.containsKey("ssl"));
        assertFalse(defaults.containsKey("tls"));

        options.setTls(false);
        var encoded = new JsonObject(Json.encode(options));
        assertFalse(encoded.containsKey("ssl"));
        assertEquals(Boolean.FALSE, encoded.getBoolean("tls"));
        var decoded = Json.decodeValue(encoded.encode(), MongoDbConnectionOptions.class);
        decoded.setTls(true);
        assertTrue(decoded.isSsl());
        decoded.setSsl(false);
        var conflict = Json.decodeValue(Json.encode(decoded), MongoDbConnectionOptions.class);
        assertThrows(IllegalArgumentException.class, conflict::isTls);
    }

    @Test
    void conflictsAreReportedBeforeLookingUpAnyHost() {
        var options = new MongoDbConnectionOptions() {
            @Override public List<String> getHosts() {
                throw new AssertionError("The pool must reject conflicting settings before reading hosts");
            }
        };
        options.setSsl(true);
        options.setTls(false);
        try (var pool = new MongoDbConnectionPool().setConnectionOptions(options)) {
            assertThrows(IllegalArgumentException.class, pool::createConnection);
            assertThrows(IllegalArgumentException.class, pool::initConnections);
        }
    }
}
