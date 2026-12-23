package com.approok.core.cluster;

import com.approok.cache.Caching;
import com.approok.core.Context;
import com.approok.core.SslConfig;
import com.approok.core.app.AppRookConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.SecurityProfile;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.json.JsonObject;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.core.type.DiscoveryType;
import io.netty.handler.ssl.SslHandler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.Serializable;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(100)
class TcpClusterSecurityContractTest {
    private static final String HOST = "127.0.0.1";
    private static final String CLUSTER_ID = "a7aa2f85-c908-4f2d-8a31-c4519b7bc501";
    private static final String FIRST_MEMBER = "b81640c6-b527-4934-a099-fac46d7b1209";
    private static final String SECOND_MEMBER = "05cdf8e2-95a2-4bda-a38c-5aca194faccf";
    // Only used to protect ephemeral stores created under @TempDir.
    private static final String STORE_PASSWORD = "fixture-only";
    private static final String STORE_TYPE = "PKCS12";
    private static final int FRAME_LIMIT = 64 * 1024;

    @Test
    void explicitClusterIdRoundTripsThroughJavaAndJsonIndependentlyOfDisplayName() throws Exception {
        var javaConfig = new ClusterConfig("initial-name");
        setClusterId(javaConfig, CLUSTER_ID);

        var jsonConfig = ClusterConfig.of(new JsonObject()
                .put("clusterName", "initial-name")
                .put("clusterId", CLUSTER_ID));
        assertEquals(CLUSTER_ID, clusterId(javaConfig));
        assertEquals(CLUSTER_ID, clusterId(jsonConfig));
        assertEquals("initial-name", jsonConfig.getClusterName());

        javaConfig.setClusterName("renamed");
        assertEquals(CLUSTER_ID, clusterId(javaConfig));
    }

    @Test
    void productionRequiresExplicitTlsSettings() throws Exception {
        assertTlsRequired(SecurityProfile.PRODUCTION);
    }

    @Test
    void legacyRequiresExplicitTlsSettings() throws Exception {
        assertTlsRequired(SecurityProfile.LEGACY);
    }

    private static void assertTlsRequired(SecurityProfile profile) throws Exception {
        try (var node = new Node(profile, loopbackConfig("no-tls", 0))) {
            var rejection = assertThrows(ExecutionException.class, node::start,
                    "Deployment must report a configuration error when cluster TLS is absent");
            assertTrue(causeMessages(rejection).contains("tls"), () -> causeMessages(rejection));
            assertNoListenerBind(node.app);
        }
    }

    @Test
    void directClusterEntryAlsoRequiresExplicitTlsSettings() throws Exception {
        try (var context = new DirectContext()) {
            var rejection = assertThrows(Exception.class, () -> context.start(loopbackConfig("direct", 0)));
            assertTrue(causeMessages(rejection).contains("tls"), () -> causeMessages(rejection));
            assertNoListenerBind(context);
        }
    }

    @Test
    void developmentChecksSeedsAndSubnetsBeforeOpeningEitherListener() throws Exception {
        for (String seed : List.of("192.0.2.1:8381", "localhost.example:8381", "127.0.0.1/7:8381")) {
            var config = loopbackConfig("local-only", 0);
            var discovery = config.getDiscoverySpiConfig();
            if (seed.contains("/")) discovery.setSubnets(List.of(seed));
            else discovery.setIps(List.of(seed));
            try (var node = new Node(SecurityProfile.DEVELOPMENT, config)) {
                var rejection = assertThrows(ExecutionException.class, node::start);
                assertTrue(causeMessages(rejection).contains("loopback"));
                assertNoListenerBind(node.app);
            }
        }
    }

    @Test
    void developmentCanUseBothOrdinaryLoopbackTransportsAndReleaseTheirPorts() throws Exception {
        try (var first = new Node(SecurityProfile.DEVELOPMENT, loopbackConfig("loopback", 0))) {
            first.start();
            int discoveryPort = first.discoveryPort();
            int communicationPort = first.communicationPort();
            assertTrue(discoveryPort > 0);
            assertTrue(communicationPort > 0);

            try (var second = new Node(SecurityProfile.DEVELOPMENT, loopbackConfig("loopback", discoveryPort))) {
                second.start();
                awaitMembership(first, second);
                verifyEventBus(first, second);
                verifyEventBus(second, first);
                int secondCommunication = second.communicationPort();
                int secondDiscovery = second.discoveryPort();
                second.close();
                assertPortsReleased(secondCommunication, secondDiscovery);
            }
            first.close();
            assertPortsReleased(communicationPort, discoveryPort);
        }
    }

    @Test
    void tlsSelectedDevelopmentRejectsInvalidLocalClusterIdsWithValidCredentials(@TempDir Path directory)
            throws Exception {
        var ca = new Authority(directory);
        var leaf = ca.issue("configured-node", FIRST_MEMBER);
        try (var valid = new Node(SecurityProfile.DEVELOPMENT, tls(loopbackConfig("valid-id", 0), ca, leaf))) {
            valid.start();
            assertTrue(valid.communicationPort() > 0);
            assertTrue(valid.discoveryPort() > 0);
        }

        for (String invalid : new String[] {null, "", "malformed", CLUSTER_ID.toUpperCase(Locale.ROOT)}) {
            var candidate = loopbackConfig("invalid-id", 0).setSslConfiguration(ca.settings(leaf));
            if (invalid != null) setClusterId(candidate, invalid);
            try (var node = new Node(SecurityProfile.DEVELOPMENT, candidate)) {
                var rejection = assertThrows(ExecutionException.class, node::start,
                        () -> "TLS startup should reject clusterId " + invalid);
                assertTrue(causeMessages(rejection).contains("clusterid"), () -> causeMessages(rejection));
                assertNoListenerBind(node.app);
            }
        }
    }

    @Test
    void trustedNodesCanRenameTheClusterAndRenewALeafWithTheSameMemberIdentity(@TempDir Path directory)
            throws Exception {
        var ca = new Authority(directory);
        var firstLeaf = ca.issue("first", FIRST_MEMBER);
        var secondLeaf = ca.issue("second", SECOND_MEMBER);
        var renewedLeaf = ca.issue("first-renewed", FIRST_MEMBER);
        assertNotEquals(firstLeaf.certificate().getPublicKey(), renewedLeaf.certificate().getPublicKey());

        String originalProcessId = exerciseTrustedPair("initial-name", ca, firstLeaf, secondLeaf);
        String renamedProcessId = exerciseTrustedPair("renamed", ca, firstLeaf, secondLeaf);
        String renewedProcessId = exerciseTrustedPair("renamed", ca, renewedLeaf, secondLeaf);
        assertNotEquals(originalProcessId, renamedProcessId, "a restart must have a new process ID");
        assertNotEquals(renamedProcessId, renewedProcessId, "a restart must have a new process ID");
    }

    @Test
    void trustedMemberCanRejoinAfterAPlannedRestart(@TempDir Path directory) throws Exception {
        var ca = new Authority(directory);
        var stayingLeaf = ca.issue("staying", FIRST_MEMBER);
        var restartingLeaf = ca.issue("restarting", SECOND_MEMBER);
        String clusterName = "planned-restart";

        try (var staying = new Node(SecurityProfile.PRODUCTION, tls(loopbackConfig(clusterName, 0), ca, stayingLeaf))) {
            staying.start();
            int seedPort = staying.discoveryPort();
            String stayingId = staying.app.id();
            String previousId;
            int communicationPort;
            int discoveryPort;
            try (var departing = new Node(SecurityProfile.PRODUCTION,
                    tls(loopbackConfig(clusterName, seedPort), ca, restartingLeaf))) {
                departing.start();
                awaitMembership(staying, departing);
                previousId = departing.app.id();
                communicationPort = departing.communicationPort();
                discoveryPort = departing.discoveryPort();
            }

            long leaveDeadline = System.nanoTime() + SECONDS.toNanos(12);
            while (staying.app.cluster().getNodeById(previousId) != null && System.nanoTime() < leaveDeadline) {
                Thread.sleep(15);
            }
            assertNull(staying.app.cluster().getNodeById(previousId), "the live peer must observe the graceful leave");
            assertTrue(staying.app.cluster().getRemoteNodes().isEmpty());
            assertPortsReleased(communicationPort, discoveryPort);

            var discovery = new DiscoveryConfig(SocketAddress.inetSocketAddress(discoveryPort, HOST))
                    .setDiscoveryType(DiscoveryType.TCP).setIps(List.of(HOST + ":" + seedPort));
            var communication = new CommunicationSpiConfig(SocketAddress.inetSocketAddress(communicationPort, HOST))
                    .setMaxInboundFrameBytes(FRAME_LIMIT);
            var newConfig = new ClusterConfig(clusterName).setDiscoverySpiConfig(discovery)
                    .setCommunicationSpiConfig(communication);
            try (var returned = new Node(SecurityProfile.PRODUCTION, tls(newConfig, ca, restartingLeaf))) {
                returned.start();
                awaitMembership(staying, returned);
                assertEquals(stayingId, staying.app.id());
                assertNotEquals(previousId, returned.app.id(), "the returning process must have a new runtime ID");
                assertNull(staying.app.cluster().getNodeById(previousId), "the old runtime ID must stay retired");
                assertEquals(communicationPort, returned.communicationPort());
                assertEquals(discoveryPort, returned.discoveryPort());
                assertPeerCertificate(staying.peer(returned).getComSocket(), restartingLeaf.certificate());
                assertPeerCertificate(staying.peer(returned).getDiscoverySocket(), restartingLeaf.certificate());
                verifyEventBus(staying, returned);
            }
        }
    }

    private static String exerciseTrustedPair(String name, Authority ca, Leaf firstLeaf, Leaf secondLeaf)
            throws Exception {
        var firstConfig = tls(loopbackConfig(name, 0), ca, firstLeaf);
        try (var first = new Node(SecurityProfile.PRODUCTION, firstConfig)) {
            first.start();
            int discoveryPort = first.discoveryPort();
            int communicationPort = first.communicationPort();
            var secondConfig = ClusterConfig.of(new JsonObject().put("clusterName", name).put("clusterId", CLUSTER_ID));
            configureLoopback(secondConfig, discoveryPort).setSslConfiguration(ca.settings(secondLeaf));

            try (var second = new Node(SecurityProfile.PRODUCTION, secondConfig)) {
                second.start();
                awaitMembership(first, second);
                assertEquals(name, first.app.cluster().getName());
                assertEquals(name, second.app.cluster().getName());

                assertPeerCertificate(first.peer(second).getComSocket(), secondLeaf.certificate());
                assertPeerCertificate(first.peer(second).getDiscoverySocket(), secondLeaf.certificate());
                assertPeerCertificate(second.peer(first).getComSocket(), firstLeaf.certificate());
                assertPeerCertificate(second.peer(first).getDiscoverySocket(), firstLeaf.certificate());
                assertEquals(FRAME_LIMIT, firstConfig.getCommunicationSpiConfig().getMaxInboundFrameBytes());
                assertEquals(FRAME_LIMIT, secondConfig.getCommunicationSpiConfig().getMaxInboundFrameBytes());
                verifyEventBus(first, second);
                verifyEventBus(second, first);
                int secondCommunication = second.communicationPort();
                int secondDiscovery = second.discoveryPort();
                second.close();
                assertPortsReleased(secondCommunication, secondDiscovery);
            }
            first.close();
            assertPortsReleased(communicationPort, discoveryPort);
            return first.app.id();
        }
    }

    private static void awaitMembership(Node first, Node second) throws InterruptedException {
        long deadline = System.nanoTime() + SECONDS.toNanos(12);
        while (System.nanoTime() < deadline && (first.peer(second) == null || second.peer(first) == null)) {
            Thread.sleep(15);
        }
        assertNotNull(first.peer(second), "first node must register the second");
        assertNotNull(second.peer(first), "second node must register the first");
        assertEquals(1, first.app.cluster().getRemoteNodes().size());
        assertEquals(1, second.app.cluster().getRemoteNodes().size());
    }

    private static void assertPeerCertificate(TCPMessageSocket socket, X509Certificate expected) throws Exception {
        assertNotNull(socket, "membership should expose the live TCP transport");
        var tls = socket.pipeline().get(SslHandler.class);
        assertNotNull(tls, "the member transport must have negotiated TLS");
        assertTrue(tls.handshakeFuture().await(5, SECONDS));
        assertTrue(tls.handshakeFuture().isSuccess(), () -> String.valueOf(tls.handshakeFuture().cause()));
        assertEquals(expected, tls.engine().getSession().getPeerCertificates()[0]);
    }

    private record Registered(String value) implements Serializable {}
    private record Other(String value) implements Serializable {}

    private static void verifyEventBus(Node first, Node second) throws Exception {
        String topic = "mtls-test.echo." + second.app.id();
        second.app.eventBus().consumer(topic,
                request -> request.replySuccess("reply:" + request.getPayload().toString()));
        var reply = new CompletableFuture<EventBusMessage>();
        first.app.eventBus().request(topic, "hello", reply::complete);
        var response = reply.get(10, SECONDS);
        assertNotNull(response.getPayload());
        assertEquals("reply:hello", response.getPayload().toString());

        var settings = second.app.cluster().getCommunicationSpi().getConfig();
        assertThrows(IllegalStateException.class, () -> settings.setAllowedSerializedTypes(Set.of(Other.class.getName())));
        String typed = "typed." + second.app.id();
        second.app.eventBus().consumer(typed, request -> {
            try {
                Registered body = request.getBodyAsObject();
                request.replySuccess(body.value());
            } catch (org.apache.commons.lang3.SerializationException rejected) {
                request.replySuccess("rejected");
            }
        });
        var rejected = new CompletableFuture<EventBusMessage>();
        first.app.eventBus().request(new EventBusMessage(new Other("other")).setTopic(typed), rejected::complete);
        assertEquals("rejected", rejected.get(10, SECONDS).getPayload().toString());
        var accepted = new CompletableFuture<EventBusMessage>();
        first.app.eventBus().request(new EventBusMessage(new Registered("registered")).setTopic(typed), accepted::complete);
        assertEquals("registered", accepted.get(10, SECONDS).getPayload().toString());
    }

    private static void assertPortsReleased(int first, int second) throws Exception {
        try (var communication = new ServerSocket(); var discovery = new ServerSocket()) {
            communication.bind(new InetSocketAddress(InetAddress.getByName(HOST), first));
            discovery.bind(new InetSocketAddress(InetAddress.getByName(HOST), second));
        }
    }

    private static void assertNoListenerBind(Context context) {
        assertTrue(context.tcpServerDiagnostics().sample(context.id(), null).listeners().isEmpty(),
                "invalid configuration should fail before either TCP listener is created");
    }

    private static ClusterConfig loopbackConfig(String name, int seedPort) throws Exception {
        return configureLoopback(new ClusterConfig(name), seedPort);
    }

    private static ClusterConfig configureLoopback(ClusterConfig config, int seedPort) throws Exception {
        // Cluster members advertise their configured ports, so reserve two concrete loopback ports.
        try (var communicationPort = boundLoopbackSocket(); var discoveryPort = boundLoopbackSocket()) {
            var discovery = new DiscoveryConfig(SocketAddress.inetSocketAddress(discoveryPort.getLocalPort(), HOST))
                    .setDiscoveryType(DiscoveryType.TCP);
            if (seedPort != 0) discovery.setIps(List.of(HOST + ":" + seedPort));
            var communication = new CommunicationSpiConfig(SocketAddress.inetSocketAddress(communicationPort.getLocalPort(), HOST))
                    .setMaxInboundFrameBytes(FRAME_LIMIT);
            return config.setDiscoverySpiConfig(discovery).setCommunicationSpiConfig(communication);
        }
    }

    private static ServerSocket boundLoopbackSocket() throws Exception {
        return new ServerSocket(0, 1, InetAddress.getByName(HOST));
    }

    private static ClusterConfig tls(ClusterConfig config, Authority ca, Leaf leaf) throws Exception {
        setClusterId(config, CLUSTER_ID);
        return config.setSslConfiguration(ca.settings(leaf));
    }

    private static void setClusterId(ClusterConfig config, String id) throws Exception {
        var setter = assertDoesNotThrow(() -> ClusterConfig.class.getMethod("setClusterId", String.class),
                "ClusterConfig should accept a deployment ID through the Java API");
        assertEquals(ClusterConfig.class, setter.getReturnType());
        assertSame(config, setter.invoke(config, id));
    }

    private static String clusterId(ClusterConfig config) throws Exception {
        var getter = assertDoesNotThrow(() -> ClusterConfig.class.getMethod("getClusterId"),
                "ClusterConfig should expose its deployment ID");
        assertEquals(String.class, getter.getReturnType());
        return (String) getter.invoke(config);
    }

    private static String causeMessages(Throwable error) {
        var messages = new StringBuilder();
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            messages.append(cause.getMessage()).append('\n');
        }
        return messages.toString().toLowerCase(Locale.ROOT);
    }

    private static final class Node implements AutoCloseable {
        private final EventBusApplication app;
        private boolean started;
        private boolean closed;

        Node(SecurityProfile profile, ClusterConfig clusterConfig) {
            app = new EventBusApplication(clusterConfig.getClusterName() + "-test", settings(profile));
            app.setClustered(true);
            clusterConfig.getCommunicationSpiConfig().setAllowedSerializedTypes(Set.of(Registered.class.getName()));
            app.setClusterConfig(clusterConfig);
        }

        void start() throws Exception {
            var result = new CompletableFuture<Void>();
            app.deploy(deployment -> {
                if (deployment.succeeded()) result.complete(null);
                else result.completeExceptionally(deployment.cause());
            });
            result.get(15, SECONDS);
            started = true;
        }

        int communicationPort() {
            return app.cluster().getCommunicationSpi().getLocalAddress().port();
        }

        int discoveryPort() {
            return app.getDiscoveryAddress().port();
        }

        ClusterNode peer(Node other) {
            return app.cluster().getNodeById(other.app.id());
        }

        @Override
        public void close() throws Exception {
            if (closed) return;
            closed = true;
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
                shutdownEventLoops(app);
            }
        }
    }

    private static AppRookConfig settings(SecurityProfile profile) {
        var settings = AppRookConfig.defaultConfig();
        if (profile != null) settings.setSecurityProfile(profile);
        settings.setContextThreadCount(1);
        settings.setWorkerThreadCount(1);
        return settings;
    }

    private static void shutdownEventLoops(Context owner) {
        var context = owner.getContextEventLoopGroup().shutdownGracefully(0, 1, SECONDS);
        var workers = owner.getWorkerEventLoopGroup().shutdownGracefully(0, 1, SECONDS);
        assertTrue(context.awaitUninterruptibly(3, SECONDS), "context group must stop");
        assertTrue(workers.awaitUninterruptibly(3, SECONDS), "worker group must stop");
    }

    private static final class DirectContext extends Context implements AutoCloseable {
        private Cluster started;

        DirectContext() {
            super(settings(null));
        }

        void start(ClusterConfig config) throws Exception {
            var cluster = Cluster.create(this, config);
            caching = new Caching(cluster);
            var result = new CompletableFuture<Cluster>();
            cluster.start(startup -> {
                if (startup.succeeded()) result.complete(startup.result());
                else result.completeExceptionally(startup.cause());
            });
            started = result.get(15, SECONDS);
        }

        @Override
        public void close() throws Exception {
            try {
                if (started != null) {
                    var stopped = new CompletableFuture<Void>();
                    started.stop(result -> {
                        if (result.succeeded()) stopped.complete(null);
                        else stopped.completeExceptionally(result.cause());
                    });
                    stopped.get(15, SECONDS);
                }
            } finally {
                shutdownEventLoops(this);
            }
        }
    }

    private record Leaf(Path store, X509Certificate certificate) {}

    private static final class Authority {
        private final Path directory;
        private final Path caStore;
        private final Path caCertificate;
        private final Path trustStore;

        Authority(Path directory) throws Exception {
            this.directory = directory;
            caStore = directory.resolve("authority.p12");
            caCertificate = directory.resolve("authority.pem");
            trustStore = directory.resolve("trust.p12");
            keytool(caStore, "-genkeypair", "-alias", "authority", "-dname", "CN=TCP cluster test CA",
                    "-keyalg", "EC", "-ext", "bc=ca:true", "-ext", "ku=keyCertSign,cRLSign", "-validity", "30");
            keytool(caStore, "-exportcert", "-alias", "authority", "-rfc", "-file", caCertificate.toString());
            trustAuthority(trustStore);
        }

        Leaf issue(String alias, String member) throws Exception {
            var store = directory.resolve(alias + ".p12");
            var csr = directory.resolve(alias + ".csr");
            var certificate = directory.resolve(alias + ".pem");
            keytool(store, "-genkeypair", "-alias", alias, "-dname", "CN=" + alias,
                    "-keyalg", "EC", "-validity", "30");
            keytool(store, "-certreq", "-alias", alias, "-file", csr.toString());
            keytool(caStore, "-gencert", "-alias", "authority", "-infile", csr.toString(),
                    "-outfile", certificate.toString(), "-rfc", "-validity", "14",
                    "-ext", "ku=digitalSignature", "-ext", "eku=serverAuth,clientAuth",
                    "-ext", "san=ip:" + HOST + ",uri:urn:approok:cluster:" + CLUSTER_ID + ":member:" + member);
            trustAuthority(store);
            keytool(store, "-importcert", "-alias", alias, "-file", certificate.toString());
            try (var input = Files.newInputStream(store)) {
                var keys = KeyStore.getInstance(STORE_TYPE);
                keys.load(input, STORE_PASSWORD.toCharArray());
                return new Leaf(store, (X509Certificate) keys.getCertificate(alias));
            }
        }

        SslConfig settings(Leaf leaf) {
            return SslConfig.create(leaf.store(), STORE_PASSWORD, STORE_TYPE, trustStore,
                    STORE_PASSWORD, STORE_TYPE).setSsl(true);
        }

        private void trustAuthority(Path store) throws Exception {
            keytool(store, "-importcert", "-alias", "authority", "-file", caCertificate.toString());
        }

        private void keytool(Path store, String... arguments) throws Exception {
            String executable = System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool";
            var command = new java.util.ArrayList<>(List.of(
                    Path.of(System.getProperty("java.home"), "bin", executable).toString(),
                    "-keystore", store.toString(), "-storetype", STORE_TYPE,
                    "-storepass", STORE_PASSWORD, "-noprompt"));
            command.addAll(List.of(arguments));
            Path output = Files.createTempFile(directory, "keytool-", ".log");
            var process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output.toFile()).start();
            try {
                assertTrue(process.waitFor(12, SECONDS), "local keytool timed out");
                assertEquals(0, process.exitValue(), () -> "keytool failed for " + arguments[0] + ": " + output);
            } finally {
                if (process.isAlive()) {
                    process.destroyForcibly();
                    assertTrue(process.waitFor(3, SECONDS), "local keytool did not terminate");
                }
            }
        }
    }
}
