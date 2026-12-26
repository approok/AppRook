package com.approok.core.socket.tcp;

import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.json.JsonObject;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.type.DiscoveryType;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ChannelFrameDefaultsTest {
    @Test void nodeAndDiscoveryUseDistinctFiniteDefaults() {
        var config = ClusterConfig.defaultConfiguration();
        assertBoth(8 * 1024 * 1024, config.getCommunicationSpiConfig());
        assertBoth(256 * 1024, config.getDiscoverySpiConfig());
        var http = new DiscoveryConfig().setDiscoveryType(DiscoveryType.HTTP);
        assertEquals(1024 * 1024, http.getMaxInboundFrameBytes());
    }

    @Test void explicitZeroUsesFiniteChannelDefault() {
        assertBoth(8 * 1024 * 1024, new CommunicationSpiConfig().setMaxInboundFrameBytes(0));
        assertBoth(256 * 1024, new DiscoveryConfig().setMaxInboundFrameBytes(0));
    }

    @Test void explicitLimitsAreRetainedByJsonAndClientCopies() {
        var config = ClusterConfig.of(new JsonObject()
                .put("communicationSpiConfig", new JsonObject().put("maxInboundFrameBytes", 4096))
                .put("discoverySpiConfig", new JsonObject().put("maxInboundFrameBytes", 1024)));
        assertBoth(4096, config.getCommunicationSpiConfig());
        assertBoth(1024, config.getDiscoverySpiConfig());
        assertThrows(IllegalArgumentException.class, () -> config.getDiscoverySpiConfig().setMaxInboundFrameBytes(-1));
    }

    @Test void copiedDiscoveryClientsOnlyUseTheReserveForDiscovery() {
        var discovery = new DiscoveryConfig();
        var restricted = discovery.getClientConfig().withDiscoveryMessagePolicy();
        assertTrue(restricted.discoveryChannel());
        assertNotNull(restricted.clusterMessages());
        var copy = new NetworkClientConfig(restricted);
        assertTrue(copy.discoveryChannel());
        assertSame(restricted.clusterMessages(), copy.clusterMessages());
        var node = copy.withClusterMessagePolicy(false, java.util.Set.of());
        assertFalse(node.discoveryChannel());
        assertThrows(IllegalStateException.class, node::withDiscoveryMessagePolicy);
        discovery.getClientConfig().setSsl(true);
        assertTrue(discovery.getClientConfig().withDiscoveryMessagePolicy().clusterMessages().requiresAuthentication());
        discovery.setDiscoveryType(DiscoveryType.HTTP);
        assertBoth(1024 * 1024, discovery);
        discovery.setMaxInboundFrameBytes(2048);
        discovery.setDiscoveryType(DiscoveryType.TCP);
        assertBoth(2048, discovery);
    }

    private static void assertBoth(int bytes, CommunicationSpiConfig config) {
        assertEquals(bytes, config.getMaxInboundFrameBytes());
        assertEquals(bytes, config.getServerConfig().getMaxInboundFrameBytes());
        assertEquals(bytes, new NetworkClientConfig(config.getClientConfig()).getMaxInboundFrameBytes());
    }
}
