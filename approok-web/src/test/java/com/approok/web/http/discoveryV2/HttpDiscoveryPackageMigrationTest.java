package com.approok.web.http.discoveryV2;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.approok.core.cluster.discovery.Discovery;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import org.junit.jupiter.api.Test;

class HttpDiscoveryPackageMigrationTest {
    @Test
    void retainsTheLegacyHttpDiscoveryNameInConfiguration() throws Exception {
        var config = new DiscoveryConfig().setDiscoveryServerAddress("http://127.0.0.1:8080/");
        var discovery = Discovery.create("com.wilabs.web.http.discoveryV2.HttpDiscoveryV2", null, config);

        assertInstanceOf(HttpDiscoveryV2.class, discovery);
        assertSame(config, discovery.getConfig());
    }
}
