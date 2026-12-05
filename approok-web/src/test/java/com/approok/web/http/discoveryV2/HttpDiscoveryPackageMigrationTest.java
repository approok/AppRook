package com.approok.web.http.discoveryV2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.approok.core.cluster.discovery.Discovery;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import org.junit.jupiter.api.Test;

class HttpDiscoveryPackageMigrationTest {
    @Test
    void retainsTheLegacyHttpDiscoveryNameInConfiguration() throws Exception {
        String address = "https://127.0.0.1:8080/discovery";
        var config = new DiscoveryConfig().setDiscoveryServerAddress(address);
        var discovery = Discovery.create("com.wilabs.web.http.discoveryV2.HttpDiscoveryV2", null, config);

        var http = assertInstanceOf(HttpDiscoveryV2.class, discovery);
        assertSame(config, http.getConfig());
        assertEquals(address, http.getHttpDiscoveryClient().getDiscoveryURL().toExternalForm());
        assertTrue(http.getHttpDiscoveryClient().getHttpClientConfig().isSsl());
    }
}
