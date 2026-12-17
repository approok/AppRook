package com.approok.core.cluster;

import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.tls.PfxConfig;
import com.approok.core.type.DiscoveryType;
import io.netty.handler.ssl.ClientAuth;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TcpTransportStartupConfigurationTest {
    @Test
    void nodeTcpChecksTheLocalSettingsAgainAfterAnIncompleteStartupConfiguration() {
        var config = cluster();
        verifyLocalRetry(config, config.getCommunicationSpiConfig(), "Node TCP");
    }

    @Test
    void tcpDiscoveryChecksTheLocalSettingsAgainAfterAnIncompleteStartupConfiguration() {
        var config = cluster();
        verifyLocalRetry(config, config.getDiscoverySpiConfig(), "TCP Discovery");
    }

    private static ClusterConfig cluster() {
        var address = SocketAddress.inetSocketAddress(0, "127.0.0.1");
        var communication = new CommunicationSpiConfig(address);
        var discovery = new DiscoveryConfig(address).setDiscoveryType(DiscoveryType.TCP);
        configure(communication);
        configure(discovery);
        return new ClusterConfig("offline-preflight")
                .setClusterId("44a2a29a-ff09-4050-9c06-a4da62bdb948")
                .setCommunicationSpiConfig(communication)
                .setDiscoverySpiConfig(discovery);
    }

    // Descriptors are enough for this pre-bind settings check. The TLS tests use real stores.
    private static void configure(CommunicationSpiConfig transport) {
        var server = transport.getServerConfig();
        server.setSsl(true);
        server.setClientAuth(ClientAuth.REQUIRE);
        server.setKeyStoreConfig(new PfxConfig());
        server.setTrustStoreConfig(new PfxConfig());

        var client = transport.getClientConfig();
        client.setSsl(true);
        client.setTrustAll(false);
        client.setKeyStoreConfig(new PfxConfig());
        client.setTrustStoreConfig(new PfxConfig());
    }

    private static void verifyLocalRetry(ClusterConfig config, CommunicationSpiConfig transport, String label) {
        var server = transport.getServerConfig();
        server.setClientAuth(ClientAuth.OPTIONAL);

        var failure = assertThrows(IllegalArgumentException.class, () -> TcpClusterStartup.validate(null, config));
        assertTrue(failure.getMessage().startsWith(label), failure::getMessage);
        assertFalse(config.getCommunicationSpiConfig().isRequirePeerAuthentication());

        server.setClientAuth(ClientAuth.REQUIRE);
        assertDoesNotThrow(() -> TcpClusterStartup.validate(null, config));
        assertTrue(config.getCommunicationSpiConfig().isRequirePeerAuthentication());
    }
}
