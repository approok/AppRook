package com.approok.web.http.discoveryV2;

import com.approok.core.app.AppRookConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.SecurityProfile;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.tls.PfxConfig;
import com.approok.core.type.DiscoveryType;
import com.approok.core.type.NodeType;
import com.approok.web.config.HttpClientConfig;
import com.approok.web.config.HttpDiscoveryServerConfig;
import io.netty.handler.ssl.ClientAuth;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.file.Path;
import java.security.cert.X509Certificate;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

/** Exercise the actual HTTPS join controller with two independent, mutually trusted members. */
class HttpJoinStatusOwnershipTest {
    @Test
    void eachMemberCanReadOnlyItsOwnConnectingOrPendingJoin(@TempDir Path directory) throws Exception {
        try (var cluster = new Fixture(directory, config -> {})) {
            cluster.joinBoth();
            cluster.assertOwners();
            cluster.assertHidden(cluster.queued, cluster.active, 0);
            cluster.assertHidden(cluster.active, cluster.queued, 0);
            cluster.assertOwners();
        }
    }

    @Test
    void aWaitRequestCannotReserveAnotherMembersPendingJoin(@TempDir Path directory) throws Exception {
        try (var cluster = new Fixture(directory, config -> {})) {
            cluster.joinBoth();
            cluster.assertHidden(cluster.active, cluster.queued, 150);
            var reply = cluster.status(cluster.queued, cluster.queued.token, 150);
            assertEquals(202, reply.code);
            assertEquals("pending", reply.json().getString("status"));
            assertTrue(Boolean.TRUE.equals(reply.json().getBoolean("waited")));
            cluster.assertOwners();
        }
    }

    record Reply(int code, byte[] body) {
        JsonObject json() { return new JsonObject(new String(body, UTF_8)); }
    }

    static final class Member {
        final SSLContext context;
        final String id = UUID.randomUUID().toString();
        final String name;
        String token;

        Member(SSLContext context, String name) {
            this.context = context;
            this.name = name;
        }
    }

    static final class Fixture implements AutoCloseable {
        private static final String HOST = "127.0.0.1";
        private static final String CLUSTER = "join-status-test";
        final Member active;
        final Member queued;
        final EventBusApplication app;
        private HttpDiscoveryV2 discovery;
        private URI root;
        private boolean started;

        Fixture(Path directory, Consumer<AppRookConfig> configure) throws Exception {
            var tls = new LocalClusterTls(directory);
            var second = tls.identity("queued", tls.clusterId);
            active = new Member(tls.client(tls.member), "member");
            queued = new Member(tls.client(second), "queued");

            var runtime = AppRookConfig.defaultConfig();
            runtime.setSecurityProfile(SecurityProfile.PRODUCTION);
            runtime.setContextThreadCount(1);
            runtime.setWorkerThreadCount(1);
            runtime.setCachePersistenceDirectory(directory.resolve("cache").toString());
            configure.accept(runtime);
            var ssl = tls.settings(tls.coordinator);
            var trust = new PfxConfig().setKeySotoreFile(ssl.getTrustStoreFilePath())
                    .setPassword(ssl.getTrustStorePassword());
            var listener = new HttpDiscoveryServerConfig().setHost(HOST).setPort(0).setJoinTimeoutMillis(45_000);
            listener.setWorkerThreads(1);
            listener.setSsl(true);
            listener.setClientAuth(ClientAuth.REQUIRE);
            listener.setSslConfiguration(ssl);
            listener.setTrustStoreConfig(trust);
            var client = new HttpClientConfig();
            client.setSsl(true);
            client.setTrustAll(false);
            client.setHostnameVerification(true);
            client.setKeyStoreConfig(ssl.getKeyStoreConfig());
            client.setTrustStoreConfig(trust);
            var settings = new DiscoveryConfig().setDiscoveryType(DiscoveryType.HTTP)
                    .setHttpDiscoveryServerConfig(listener).setHttpDiscoveryClientConfig(client);
            var tcp = new CommunicationSpiConfig(SocketAddress.inetSocketAddress(port(), HOST));
            tcp.setRequirePeerAuthentication(true);
            tcp.setSsl(true);
            tcp.setClientAuth(ClientAuth.REQUIRE);
            tcp.getServerConfig().setWorkerThreads(1);
            app = new EventBusApplication("coordinator", runtime);
            app.setClusterConfig(new ClusterConfig(CLUSTER).setClusterId(tls.clusterId).setSslConfiguration(ssl)
                    .setCommunicationSpiConfig(tcp).setDiscoverySpiConfig(settings));
        }

        void joinBoth() throws Exception {
            var ready = new CompletableFuture<Void>();
            app.deploy(result -> {
                if (result.succeeded()) ready.complete(null);
                else ready.completeExceptionally(result.cause());
            });
            ready.get(15, SECONDS);
            started = true;
            discovery = (HttpDiscoveryV2) app.cluster().getDiscoverySpi();
            int port = discovery.getHttpServer().getConfig().getPort();
            assertTrue(port > 0);
            root = URI.create("https://" + HOST + ":" + port + "/dsc/");
            join(active);
            join(queued);
            assertFalse(active.token.equals(queued.token));
            assertTrue(discovery.isJoinActive(active.token));
            assertFalse(discovery.isJoinActive(queued.token));
        }

        private static int port() throws Exception {
            try (var probe = new ServerSocket(0, 1, InetAddress.getByName(HOST))) {
                return probe.getLocalPort();
            }
        }

        // Deliberately leave the mesh unfinished so the queue has one live and one pending record.
        private void join(Member member) throws Exception {
            var entry = new JsonObject().put("clusterName", CLUSTER).put("id", member.id).put("name", member.name)
                    .put("joinTime", System.nanoTime()).put("nodeType", NodeType.EventBusApp.value)
                    .put("addresses", new JsonArray()).put("attributes", new JsonObject())
                    .put("comAddress", new JsonObject().put("host", HOST).put("port", port()));
            var offer = post(member, "joinRequest", new JsonArray().add(entry).encode().getBytes(UTF_8));
            assertEquals(202, offer.code);
            assertEquals("accepted", offer.json().getString("status"));
            member.token = offer.json().getString("token");
            assertNotNull(member.token);
            assertFalse(member.token.isBlank());
        }

        private Reply post(Member member, String route, byte[] payload) throws Exception {
            var connection = (HttpsURLConnection) root.resolve(route).toURL().openConnection(Proxy.NO_PROXY);
            try {
                connection.setSSLSocketFactory(member.context.getSocketFactory());
                connection.setConnectTimeout(4_000);
                connection.setReadTimeout(5_000);
                connection.setInstanceFollowRedirects(false);
                connection.setRequestMethod("POST");
                connection.setRequestProperty("Connection", "close");
                connection.setRequestProperty("Content-Type", "application/json");
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(payload.length);
                try (var out = connection.getOutputStream()) { out.write(payload); }
                int code = connection.getResponseCode();
                var chain = connection.getLocalCertificates();
                assertNotNull(chain, "The coordinator must request a client certificate");
                assertEquals("CN=" + member.name, ((X509Certificate) chain[0]).getSubjectX500Principal().getName());
                try (var input = code >= 400 ? connection.getErrorStream() : connection.getInputStream()) {
                    assertNotNull(input, "Expected an HTTP response body");
                    return new Reply(code, input.readAllBytes());
                }
            } finally {
                connection.disconnect();
            }
        }

        static byte[] request(String token, int waitMillis) {
            var body = new JsonObject().put("token", token);
            if (waitMillis > 0) body.put("waitMillis", waitMillis);
            return body.encode().getBytes(UTF_8);
        }

        Reply status(Member caller, String token, int waitMillis) throws Exception {
            return post(caller, "joinStatus", request(token, waitMillis));
        }

        void assertOwners() throws Exception {
            assertOwner(active, "connecting");
            assertOwner(queued, "pending");
        }

        private void assertOwner(Member owner, String expected) throws Exception {
            var response = status(owner, owner.token, 0);
            assertEquals(202, response.code);
            var json = response.json();
            assertEquals(expected, json.getString("status"));
            assertEquals(owner.id, json.getString("nodeId"));
            assertTrue(owner.token.equals(json.getString("token")));
        }

        void assertHidden(Member caller, Member owner, int waitMillis) throws Exception {
            String unknown = UUID.randomUUID().toString();
            assertEquals(owner.token.length(), unknown.length());
            assertNull(discovery.getJoinStatus(unknown));
            var first = snapshot(active);
            var second = snapshot(queued);
            var absent = status(caller, unknown, waitMillis);
            assertEquals(404, absent.code);
            assertEquals("failed", absent.json().getString("status"));
            assertEquals("token not found", absent.json().getString("cause"));
            assertEquals(2, absent.json().size());
            assertUnchanged(first, second, unknown);
            var other = status(caller, owner.token, waitMillis);
            assertEquals(absent.code, other.code);
            assertArrayEquals(absent.body, other.body);
            assertUnchanged(first, second, unknown);
        }

        private void assertUnchanged(State first, State second, String unknown) throws Exception {
            assertNull(discovery.getJoinStatus(unknown));
            assertTrue(first.equals(snapshot(active)), "Active admission changed");
            assertTrue(second.equals(snapshot(queued)), "Queued admission changed");
        }

        // Status JSON alone cannot reveal replacement of an attempt, a reset expiry or a stray waiter.
        private record State(Object attempt, Object expiry, long deadline, boolean active, String status) {}

        private State snapshot(Member owner) throws Exception {
            synchronized (discovery) {
                var records = (Map<?, ?>) field(discovery, "joinsByToken");
                assertEquals(2, records.size());
                var attempt = records.get(owner.token);
                assertNotNull(attempt);
                assertNull(field(attempt, "statusWaiter"));
                return new State(attempt, field(attempt, "expiry"), (long) field(attempt, "deadlineNanos"),
                        discovery.isJoinActive(owner.token), discovery.getJoinStatus(owner.token).encode());
            }
        }

        private static Object field(Object instance, String name) throws Exception {
            var f = instance.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return f.get(instance);
        }

        @Override public void close() throws Exception {
            try {
                if (started) {
                    var stopped = new CompletableFuture<Void>();
                    app.stopApplication(result -> {
                        if (result.succeeded()) stopped.complete(null);
                        else stopped.completeExceptionally(result.cause());
                    });
                    stopped.get(15, SECONDS);
                }
            } finally {
                app.getContextEventLoopGroup().shutdownGracefully(0, 2, SECONDS).syncUninterruptibly();
                app.getWorkerEventLoopGroup().shutdownGracefully(0, 2, SECONDS).syncUninterruptibly();
            }
        }
    }
}
