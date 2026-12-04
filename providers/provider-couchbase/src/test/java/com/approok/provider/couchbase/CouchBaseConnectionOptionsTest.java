package com.approok.provider.couchbase;

import com.couchbase.client.core.env.SeedNode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CouchBaseConnectionOptionsTest {
    @Test
    void parsesExplicitSeedAndManagementPorts() {
        var options = new CouchBaseConnectionOptions();
        options.setHosts(List.of("first.example.invalid:11210/8092", "second.example.invalid:11211/8093"));

        options.buildURL();

        assertEquals(Set.of(
                SeedNode.create("first.example.invalid", Optional.of(11210), Optional.of(8092)),
                SeedNode.create("second.example.invalid", Optional.of(11211), Optional.of(8093))),
                options.getNodes());
    }
}
