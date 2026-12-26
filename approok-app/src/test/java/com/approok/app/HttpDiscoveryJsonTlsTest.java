package com.approok.app;

import static org.junit.jupiter.api.Assertions.*;

import com.approok.core.SslConfig;
import com.approok.core.app.SecurityProfile;
import com.approok.core.app.WiApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.cluster.Cluster;
import com.approok.core.json.JsonObject;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpi;
import com.approok.core.tls.KeyStoreConfig;
import com.approok.web.config.HttpClientConfig;
import com.approok.web.config.HttpDiscoveryServerConfig;
import com.approok.web.http.HttpMessageSocket;
import com.approok.web.http.HttpRequest;
import com.approok.web.http.HttpServer;
import com.approok.web.http.HttpServerChannelInitializer;
import com.approok.web.http.client.HttpClient;
import com.approok.web.http.discoveryV2.HttpDiscoveryV2;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.ssl.ClientAuth;
import io.netty.handler.ssl.SslHandler;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLPeerUnverifiedException;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Exercise the JSON launcher and cluster TLS preparation without deploying an application. */
class HttpDiscoveryJsonTlsTest {
    @TempDir Path dir;
    private final String clusterId = UUID.randomUUID().toString();
    private final List<WiApplication> apps = new ArrayList<>();

    private final class Member {
        final String type;
        final String keyPass = UUID.randomUUID().toString();
        final String spiPass = UUID.randomUUID().toString();
        final String listenerPass = UUID.randomUUID().toString();
        final Path key, spi, listener;
        final X509Certificate certificate;

        Member(String name, String type) throws Exception {
            this.type = type;
            key = dir.resolve(name + "-key");
            spi = dir.resolve(name + "-spi");
            listener = dir.resolve(name + "-listener");
            var generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            var pair = generator.generateKeyPair();
            var subject = new X500Name("CN=" + name);
            var now = Instant.now();
            var builder = new JcaX509v3CertificateBuilder(subject, BigInteger.ONE,
                Date.from(now.minusSeconds(60)), Date.from(now.plusSeconds(3600)), subject, pair.getPublic());
            String uri = "urn:approok:cluster:" + clusterId + ":member:" + UUID.randomUUID();
            builder.addExtension(Extension.subjectAlternativeName, false, new GeneralNames(new GeneralName[]{
                new GeneralName(GeneralName.uniformResourceIdentifier, uri),
                new GeneralName(GeneralName.iPAddress, "127.0.0.1")}));
            certificate = new JcaX509CertificateConverter().getCertificate(builder.build(
                new JcaContentSignerBuilder("SHA256withRSA").build(pair.getPrivate())));
            var store = KeyStore.getInstance(type);
            store.load(null, null);
            store.setKeyEntry("node", pair.getPrivate(), keyPass.toCharArray(), new X509Certificate[]{certificate});
            try (var out = Files.newOutputStream(key)) { store.store(out, keyPass.toCharArray()); }
        }

        void trust(Path path, String password, Member peer) throws Exception {
            var store = KeyStore.getInstance(type);
            store.load(null, null);
            store.setCertificateEntry("peer", peer.certificate);
            try (var out = Files.newOutputStream(path)) { store.store(out, password.toCharArray()); }
        }

        JsonObject tls(Path trust, String password) {
            var ssl = new JsonObject().put("ssl", true).put("disabledTrustManager", false)
                .put("keyStoreType", type).put("keyStoreFilePath", key.toString()).put("keyStorePassword", keyPass);
            if (trust != null) ssl.put("trustStoreType", type).put("trustStoreFilePath", trust.toString())
                .put("trustStorePassword", password);
            return ssl;
        }

        WiApplication build(JsonObject serverTls) throws Exception {
            return build(serverTls, tls(spi,spiPass));
        }

        WiApplication build(JsonObject serverTls, JsonObject clusterTls) throws Exception {
            var dc = new JsonObject().put("discoveryType", "HTTP").put("hostnameVerification", true)
                .put("requirePeerAuthentication", true).put("trustAll", false)
                .put("discoveryServerAddress", "https://127.0.0.1:8381/dsc");
            if (serverTls != null) dc.put("httpDiscoveryServerConfig", new JsonObject()
                .put("ssl", true).put("host","127.0.0.1").put("port",8381).put("clientAuth","REQUIRE")
                .put("sslConfiguration", serverTls));
            var node = new JsonObject().put("requirePeerAuthentication", true).put("hostnameVerification", true)
                .put("trustAll", false).put("clientAuth", "REQUIRE");
            var cluster = new JsonObject().put("clusterName", "local").put("clusterId", clusterId)
                .put("sslConfiguration", clusterTls).put("communicationSpiConfig",node).put("discoverySpiConfig",dc);
            var json = new JsonObject().put("name", "local").put("type","EventBusApp")
                .put("appRookConfig", new JsonObject().put("securityProfile", "PRODUCTION")
                    .put("contextThreadCount", 1).put("workerThreadCount", 1))
                .put("eventBusConfig", new JsonObject()).put("clusterConfig", cluster);
            var wrapper = new AbstractApplication() {
                @Override public void built(WiApplication runtime) { /* Do not deploy. */ }
                @Override public void deployed(WiApplication runtime) { fail("Unexpected deployment"); }
                @Override public void stop(Handler<AsyncResult<Void>> handler) {}
                @Override public void onBuildException(Throwable error) { fail("Configuration rejected", error); }
            };
            var init = new ApplicationInitializer(new String[0], wrapper);
            init.setConfig(json);
            wrapper.setConfig(init.getConfig());
            init.build();
            var app = wrapper.getApplication();
            assertNotNull(app);
            apps.add(app);
            // Reproduce deploy's validated profile snapshot without starting any listeners.
            var selected = app.getAppRookConfig().getSecurityProfile();
            assertEquals(SecurityProfile.PRODUCTION, selected);
            var profile = WiApplication.class.getDeclaredField("deploymentSecurityProfile");
            profile.setAccessible(true);
            profile.set(app, selected);
            var cfg = app.getClusterConfig();
            var setup = WiApplication.class.getDeclaredMethod("initializeSslConfig", SslConfig.class, Handler.class);
            setup.setAccessible(true);
            Handler<Object> failed = result -> fail("TLS preparation failed");
            assertFalse((boolean)setup.invoke(app, cfg.getSslConfiguration(), failed));
            if (clusterTls.containsKey("trustStorePassword")) {
                checkStore(cfg.getDiscoverySpiConfig().getClientConfig().getTrustStoreConfig(),spi,spiPass,"SPI");
            }
            return app;
        }
    }

    @AfterEach void shutdown() {
        for (var app : apps) {
            app.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
            app.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
        }
    }

    private static HttpDiscoveryV2 discovery(WiApplication app) {
        var cfg = app.getClusterConfig();
        var cluster = new Cluster();
        cluster.setContext(app);
        cluster.setName(cfg.getClusterName());
        cluster.setClusterConfig(cfg);
        app.cluster(cluster);
        var discovery = new HttpDiscoveryV2(app,cfg.getDiscoverySpiConfig());
        cluster.setDiscoverySpi(discovery);
        cluster.setCommunicationSpi(new CommunicationSpi(
                app, cluster, cfg.getCommunicationSpiConfig()));
        return discovery;
    }

    private static AsyncResult<Void> preBind(HttpDiscoveryV2 discovery) {
        var done = new AtomicReference<AsyncResult<Void>>();
        discovery.resetCommPort(done::set);
        return Objects.requireNonNull(done.get());
    }

    private static SSLPeerUnverifiedException tlsRejection(AsyncResult<Void> result) {
        var invalid = assertInstanceOf(IllegalArgumentException.class, result.cause());
        assertEquals("Invalid HTTP Discovery transport", invalid.getMessage());
        return assertInstanceOf(SSLPeerUnverifiedException.class, invalid.getCause());
    }

    private static void checkStore(KeyStoreConfig actual, Path file, String password, String label) {
        assertNotNull(actual, label);
        assertEquals(file, actual.getKeyStoreFile().toPath(), label);
        assertNotNull(actual.getBuffer(), label);
        assertTrue(Arrays.equals(password.toCharArray(),actual.getPassword()), label);
    }

    @Test void jksListenerAndDefaultClient() throws Exception { readback("JKS"); }
    @Test void pkcs12ListenerAndDefaultClient() throws Exception { readback("PKCS12"); }

    private void readback(String type) throws Exception {
        var owner = new Member("owner",type);
        var peer = new Member("peer",type);
        owner.trust(owner.spi,owner.spiPass,peer);
        owner.trust(owner.listener,owner.listenerPass,peer);
        var selected = discovery(owner.build(owner.tls(owner.listener,owner.listenerPass)));
        var server = selected.getHttpDiscoveryServerConfig();
        var client = selected.getHttpDiscoveryClient().getHttpClientConfig();
        assertEquals(ClientAuth.REQUIRE, server.getClientAuth());
        assertTrue(client.isSsl() && client.isHostnameVerification() && !client.isTrustAll());
        checkStore(server.getKeyStoreConfig(), owner.key,owner.keyPass,"listener key");
        checkStore(client.getKeyStoreConfig(), owner.key,owner.keyPass,"client key");
        assertAll(
            () -> checkStore(server.getTrustStoreConfig(), owner.listener,owner.listenerPass,"listener trust"),
            () -> checkStore(client.getTrustStoreConfig(), owner.spi,owner.spiPass,"client trust"));
        var check = preBind(selected);
        if (check.failed()) fail("Configured member rejected", check.cause());
    }

    @Test void jksRejectsMissingTrustAndKeepsExplicitSettings() throws Exception { verifyInputs("JKS"); }
    @Test void pkcs12RejectsMissingTrustAndKeepsExplicitSettings() throws Exception { verifyInputs("PKCS12"); }

    private void verifyInputs(String type) throws Exception {
        var member = new Member("member",type);
        var peer = new Member("peer",type);
        member.trust(member.spi,member.spiPass,peer);
        member.trust(member.listener,member.listenerPass,peer);

        // A valid cluster trust store must not supply the listener's missing trust.
        var noListenerTrust = discovery(member.build(member.tls(null,null)));
        assertNull(noListenerTrust.getHttpDiscoveryServerConfig().getTrustStoreConfig());
        tlsRejection(preBind(noListenerTrust));

        var missingPassword = member.tls(member.listener,member.listenerPass);
        missingPassword.remove("trustStorePassword");
        var noPassword = discovery(member.build(missingPassword));
        assertNull(noPassword.getHttpDiscoveryServerConfig().getTrustStoreConfig());
        tlsRejection(preBind(noPassword));

        var clientApp = member.build(null);
        clientApp.getClusterConfig().getDiscoverySpiConfig().getClientConfig().setTrustStoreConfig(null);
        var noSpiTrust = discovery(clientApp);
        assertNull(noSpiTrust.getHttpDiscoveryClient().getHttpClientConfig().getTrustStoreConfig());
        tlsRejection(preBind(noSpiTrust));

        var app = member.build(member.tls(member.listener,member.listenerPass));
        var dc = app.getClusterConfig().getDiscoverySpiConfig();
        var server = (HttpDiscoveryServerConfig)dc.getHttpDiscoveryServerConfig();
        var custom = new HttpClientConfig();
        custom.setConnectTimeout(1729);
        custom.setSsl(true).setHostnameVerification(true).setKeyStoreConfig(server.getKeyStoreConfig());
        var explicit = server.getTrustStoreConfig();
        custom.setTrustStoreConfig(explicit);
        dc.setHttpDiscoveryClientConfig(custom);
        var spi = dc.getClientConfig().getTrustStoreConfig();
        server.setTrustStoreConfig(spi);
        var result = discovery(app);
        assertSame(custom,dc.getHttpDiscoveryClientConfig());
        assertSame(explicit,custom.getTrustStoreConfig());
        assertSame(spi,result.getHttpDiscoveryServerConfig().getTrustStoreConfig());
        var http = result.getHttpDiscoveryClient().getHttpClientConfig();
        assertEquals(1729,http.getConnectTimeout());
        checkStore(http.getTrustStoreConfig(),member.listener,member.listenerPass,"explicit client trust");
        assertTrue(preBind(result).succeeded());
        custom.setTrustStoreConfig(null);
        var incomplete = discovery(app);
        assertNull(incomplete.getHttpDiscoveryClient().getHttpClientConfig().getTrustStoreConfig());
        tlsRejection(preBind(incomplete));
    }

    @Test void jksRejectsMissingSpiPasswordAndWrongListenerMember() throws Exception { verifyIdentity("JKS"); }
    @Test void pkcs12RejectsMissingSpiPasswordAndWrongListenerMember() throws Exception { verifyIdentity("PKCS12"); }

    private void verifyIdentity(String type) throws Exception {
        var member = new Member("member",type);
        var peer = new Member("peer",type);
        member.trust(member.spi,member.spiPass,peer);
        member.trust(member.listener,member.listenerPass,peer);
        var clusterTls = member.tls(member.spi,member.spiPass);
        clusterTls.remove("trustStorePassword");
        var noPassword = discovery(member.build(member.tls(member.listener,member.listenerPass),clusterTls));
        assertNull(noPassword.getHttpDiscoveryClient().getHttpClientConfig().getTrustStoreConfig());
        tlsRejection(preBind(noPassword));

        var wrongIdentity = discovery(member.build(peer.tls(member.listener,member.listenerPass)));
        checkStore(wrongIdentity.getHttpDiscoveryServerConfig().getTrustStoreConfig(),
                member.listener,member.listenerPass,"listener trust");
        var rejected = preBind(wrongIdentity);
        assertEquals("Node TCP and Discovery require the same local member identity", tlsRejection(rejected).getMessage());
    }

    @Test void jksMutualTlsAndWrongTrust() throws Exception { exerciseTls("JKS"); }
    @Test void pkcs12MutualTlsAndWrongTrust() throws Exception { exerciseTls("PKCS12"); }

    private void exerciseTls(String type) throws Exception {
        var owner = new Member("owner",type);
        var peer = new Member("peer",type);
        owner.trust(owner.spi,owner.spiPass,peer);
        owner.trust(owner.listener,owner.listenerPass,peer);
        peer.trust(peer.spi,peer.spiPass,owner);
        var serverApp = owner.build(owner.tls(owner.listener,owner.listenerPass));
        var clientApp = peer.build(null);
        var server = discovery(serverApp);
        var client = discovery(clientApp);
        assertTrue(preBind(server).succeeded());
        assertTrue(preBind(client).succeeded());
        var listener = (HttpDiscoveryServerConfig)server.getHttpDiscoveryServerConfig();
        var caller = client.getHttpDiscoveryClient().getHttpClientConfig();
        checkStore(caller.getTrustStoreConfig(),peer.spi,peer.spiPass,"client-only trust");
        exchange(serverApp,listener,clientApp,caller,owner,peer);

        // The SPI still trusts the peer. The listener has its own unrelated trust set.
        owner.trust(owner.listener,owner.listenerPass,owner);
        var wrongServerApp = owner.build(owner.tls(owner.listener,owner.listenerPass));
        var wrongServer = discovery(wrongServerApp);
        assertTrue(preBind(wrongServer).succeeded());
        rejectTls(() -> exchange(wrongServerApp,(HttpDiscoveryServerConfig)wrongServer.getHttpDiscoveryServerConfig(),
                clientApp,caller,owner,peer));

        peer.trust(peer.spi,peer.spiPass,peer);
        var wrongClientApp = peer.build(null);
        var wrongClient = discovery(wrongClientApp);
        assertTrue(preBind(wrongClient).succeeded());
        rejectTls(() -> exchange(serverApp,listener,wrongClientApp,
                wrongClient.getHttpDiscoveryClient().getHttpClientConfig(),owner,peer));
    }

    private static void rejectTls(org.junit.jupiter.api.function.Executable attempt) {
        Throwable cause = assertThrows(Exception.class,attempt);
        while (!(cause instanceof SSLHandshakeException) && cause.getCause() != null) cause = cause.getCause();
        assertInstanceOf(SSLHandshakeException.class,cause);
    }

    private static final class Socket extends HttpMessageSocket<HttpRequest> {
        @Override public InetSocketAddress localAddress() { return InetSocketAddress.createUnresolved("127.0.0.1",8381); }
        void closeStub() throws java.io.IOException { javaChannel().close(); }
    }

    private static final class Initializer extends HttpServerChannelInitializer {
        Initializer(HttpServer server, HttpDiscoveryServerConfig config) { super(server, config); }
        SSLEngine engine(Socket channel) throws Exception {
            initChannel(channel);
            return channel.pipeline().get(SslHandler.class).engine();
        }
    }

    private static void exchange(WiApplication serverApp, HttpDiscoveryServerConfig listener, WiApplication clientApp,
                                 HttpClientConfig caller, Member owner, Member peer) throws Exception {
        assertEquals(ClientAuth.REQUIRE,listener.getClientAuth());
        assertNotNull(listener.getTrustStoreConfig());
        assertNotNull(caller.getTrustStoreConfig());
        assertTrue(caller.isHostnameVerification() && !caller.isTrustAll());
        var server = new HttpServer(serverApp,listener) { @Override public void initEventLoops() {} };
        var client = new HttpClient(clientApp,caller);
        client.setRemoteAddress(SocketAddress.inetSocketAddress(8381,"127.0.0.1"));
        var a = new Socket();
        var b = new Socket();
        try {
            var incoming = new Initializer(server,listener).engine(a);
            client.initSslHandler(b,b.pipeline());
            var outgoing = b.pipeline().get(SslHandler.class).engine();
            assertTrue(incoming.getNeedClientAuth());
            assertEquals("HTTPS",outgoing.getSSLParameters().getEndpointIdentificationAlgorithm());
            var sh = new SslHandler(incoming);
            var ch = new SslHandler(outgoing);
            var left = new EmbeddedChannel(sh);
            var right = new EmbeddedChannel(ch);
            try {
                for (int i = 0; i < 50 && (!sh.handshakeFuture().isDone() || !ch.handshakeFuture().isDone()); i++) {
                    transfer(right,left);
                    transfer(left,right);
                }
                assertTrue(sh.handshakeFuture().isSuccess());
                assertTrue(ch.handshakeFuture().isSuccess());
                assertTrue(peer.certificate.equals(incoming.getSession().getPeerCertificates()[0]));
                assertTrue(owner.certificate.equals(outgoing.getSession().getPeerCertificates()[0]));
            } finally {
                try { left.finishAndReleaseAll(); } finally { right.finishAndReleaseAll(); }
            }
        } finally {
            try { a.closeStub(); } finally { b.closeStub(); }
        }
    }

    private static void transfer(EmbeddedChannel from, EmbeddedChannel to) {
        Object next;
        while ((next = from.readOutbound()) != null) to.writeInbound(next);
        to.runPendingTasks();
        to.checkException();
    }
}
