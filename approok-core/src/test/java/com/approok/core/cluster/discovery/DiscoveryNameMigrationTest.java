package com.approok.core.cluster.discovery;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.junit.jupiter.api.Test;

class DiscoveryNameMigrationTest {
    @Test
    void acceptsThePreviousNameOfTheBuiltInDiscoveryService() throws Exception {
        var config = new DiscoveryConfig();
        var service = Discovery.create("com.wilabs.core.cluster.discovery.TCPDiscovery", null, config);

        assertInstanceOf(TCPDiscovery.class, service);
        assertSame(config, service.getConfig());
    }
}
