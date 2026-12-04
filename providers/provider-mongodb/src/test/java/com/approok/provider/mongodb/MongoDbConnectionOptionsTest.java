package com.approok.provider.mongodb;

import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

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
}
