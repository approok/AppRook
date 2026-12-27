package com.approok.examples.cluster;

import com.approok.core.app.AppRookConfig;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.json.JsonObject;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.socket.tcp.TcpMemoryBudget;
import com.approok.core.socket.tcp.TcpMemoryBudget.Mode;
import com.approok.core.socket.tcp.TcpMemoryBudget.Settings;
import com.approok.core.type.DiscoveryType;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.TooLongFrameException;
import io.netty.handler.ssl.ClientAuth;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ClusterTransportExampleTest {
    private static JsonObject example(String name) throws IOException {
        String path = "/examples/cluster/" + name + ".json";
        try (var in = ClusterTransportExampleTest.class.getResourceAsStream(path)) {
            assertNotNull(in, path);
            var root = new JsonObject(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            assertEquals("EventBusApp", root.getString("type"));
            assertEquals(0, root.getJsonObject("eventBusConfig").getJsonArray("accessEntry").size());
            assertEquals(0, root.getJsonObject("clusterConfig").getJsonObject("communicationSpiConfig")
                    .getJsonArray("allowedSerializedTypes").size());
            return root;
        }
    }

    @Test
    void developmentStartsOnLoopbackWithNoRemoteSeeds() throws IOException {
        var root = example("development");
        var app = root.getJsonObject("appRookConfig");
        assertEquals("Development", app.getString("securityProfile"));
        assertEquals(new Settings(Mode.SIMPLE, 16L << 20, 2L << 20, null, null, null),
                AppRookConfig.of(app).getTcpMemory());
        var cluster = ClusterConfig.of(root.getJsonObject("clusterConfig"));
        var discovery = cluster.getDiscoverySpiConfig();
        assertEquals(DiscoveryType.TCP, discovery.getDiscoveryType());
        assertTrue(discovery.getIps().isEmpty());
        checkChannel(cluster.getCommunicationSpiConfig(), 4381, 2 << 20, false);
        checkChannel(discovery, 45300, 64 << 10, false);
    }

    @Test
    void productionRequiresMutualTlsOnBothChannels() throws IOException {
        var root = example("production");
        var app = root.getJsonObject("appRookConfig");
        assertEquals("Production", app.getString("securityProfile"));
        assertEquals(new Settings(Mode.ADAPTIVE, 32L << 20, 4L << 20, 8L << 20, 75, 92),
                AppRookConfig.of(app).getTcpMemory());

        // Keep store references literal. This check never opens a store or reads an environment variable.
        var config = root.getJsonObject("clusterConfig");
        assertEquals("$ENV(APPROOK_CLUSTER_ID)", config.getString("clusterId"));
        assertEquals("$ENV(APPROOK_MEMBER_NAME)", root.getString("name"));
        var cluster = ClusterConfig.of(new JsonObject(config.encode()
                .replace("$ENV(APPROOK_MEMBER_IP)", "127.0.0.1")
                .replace("$ENV(APPROOK_DISCOVERY_SEED)", "127.0.0.1:45301")
                .replace("$ENV(APPROOK_CLUSTER_ID)", "0d810abb-d8f6-4eeb-8e68-09bc292dd5d9")));
        var tls = cluster.getSslConfiguration();
        assertTrue(tls.isSsl());
        assertFalse(tls.isDisabledTrustManager());
        assertEquals("PKCS12", tls.getKeyStoreType());
        assertEquals("PKCS12", tls.getTrustStoreType());
        assertEquals("$ENV(APPROOK_NODE_STORE_PATH)", tls.getKeyStoreFilePath().toString());
        assertEquals("$ENV(APPROOK_TRUST_STORE_PATH)", tls.getTrustStoreFilePath().toString());
        assertEquals("$ENV(APPROOK_NODE_STORE_PASSWORD)", tls.getKeyStorePassword());
        assertEquals("$ENV(APPROOK_TRUST_STORE_PASSWORD)", tls.getTrustStorePassword());
        var discovery = cluster.getDiscoverySpiConfig();
        assertEquals(DiscoveryType.TCP, discovery.getDiscoveryType());
        assertEquals(List.of("127.0.0.1:45301"), List.copyOf(discovery.getIps()));
        checkChannel(cluster.getCommunicationSpiConfig(), 4381, 4 << 20, true);
        checkChannel(discovery, 45300, 128 << 10, true);
    }

    private static void checkChannel(CommunicationSpiConfig channel, int port, int bytes, boolean secure) {
        var server = channel.getServerConfig();
        var client = channel.getClientConfig();
        assertEquals("127.0.0.1", server.getHost());
        assertEquals(port, server.getPort());
        assertEquals(bytes, server.getMaxInboundFrameBytes());
        assertEquals(bytes, client.getMaxInboundFrameBytes());
        assertEquals(secure, channel.isRequirePeerAuthentication());
        assertEquals(secure, server.isSsl());
        assertEquals(secure, client.isSsl());
        assertFalse(client.isTrustAll());
        if (secure) {
            assertEquals(ClientAuth.REQUIRE, server.getClientAuth());
            assertTrue(client.isHostnameVerification());
            assertEquals("HTTPS", client.getHostnameVerificationAlgorithm());
        }
    }

    @Test
    void ordinaryTrafficCannotConsumeTheDiscoveryReserve() throws IOException {
        for (String profile : List.of("development", "production")) {
            var settings = AppRookConfig.of(example(profile).getJsonObject("appRookConfig")).getTcpMemory();
            var budget = new TcpMemoryBudget(settings);
            var channel = new EmbeddedChannel();
            long dataBytes = settings.totalBytes() - settings.reservedBytes();
            try {
                // Charge aggregate capacity without allocating message bodies.
                try (var data = budget.begin(channel, false); var discovery = budget.begin(channel, true)) {
                    data.growTo(dataBytes);
                    assertThrows(TooLongFrameException.class, () -> data.growTo(dataBytes + 1));
                    discovery.growTo(settings.reservedBytes());
                    assertThrows(TooLongFrameException.class, () -> discovery.growTo(settings.reservedBytes() + 1));
                }
                try (var next = budget.begin(channel, false)) {
                    next.growTo(dataBytes);
                }
            } finally {
                channel.finishAndReleaseAll();
            }
        }
    }
}
