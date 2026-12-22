package com.approok.bench;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.core.tls.JksConfig;
import com.approok.core.type.DiscoveryType;

import io.netty.handler.ssl.ClientAuth;
import io.netty.handler.ssl.SslHandler;

/** One pre-provisioned identity for both client and server on both TCP transports. */
final class B1PairTls {
    private B1PairTls() {}

    static ClusterConfig load(B1Pair pair, B1Pair.Member local, String directory) {
        if (directory == null || directory.isBlank()) {
            throw new IllegalArgumentException("B1 pair requires APPROOK_B1_TLS_DIR");
        }
        try {
            Path root = Path.of(directory);
            JksConfig identity = readStore(root, "identity", local);
            JksConfig trust = readStore(root, "trust", null);
            return configure(pair, local, identity, trust);
        } catch (Exception invalid) {
            // Store paths, aliases and provider diagnostics can contain private input.
            throw new IllegalArgumentException("B1 pair requires valid identity and trust stores for this role");
        }
    }

    private static JksConfig readStore(Path root, String name, B1Pair.Member local) throws Exception {
        String password = Files.readString(root.resolve(name + ".password")).replaceFirst("\\R\\z", "");
        if (password.isBlank() || password.indexOf('\n') >= 0 || password.indexOf('\r') >= 0) {
            throw new IllegalArgumentException();
        }
        byte[] bytes = Files.readAllBytes(root.resolve(name + ".jks"));
        var store = KeyStore.getInstance("JKS");
        char[] secret = password.toCharArray();
        try {
            store.load(new ByteArrayInputStream(bytes), secret);
            int entries = 0;
            for (String alias : Collections.list(store.aliases())) {
                if (local == null) {
                    if (!store.isCertificateEntry(alias)) throw new IllegalArgumentException();
                    entries++;
                } else if (store.isKeyEntry(alias)) {
                    if (!(store.getKey(alias, secret) instanceof java.security.PrivateKey)) {
                        throw new IllegalArgumentException();
                    }
                    verifyCertificate(store.getCertificateChain(alias), local);
                    entries++;
                }
            }
            if (entries == 0 || (local != null && entries != 1)) throw new IllegalArgumentException();
            return new JksConfig().setBuffer(Buffer.buffer(bytes)).setPassword(password);
        } finally {
            Arrays.fill(secret, '\0');
        }
    }

    static ClusterConfig configure(B1Pair pair, B1Pair.Member local, JksConfig identity, JksConfig trust) {
        if (identity == null || trust == null || identity == trust) {
            throw new IllegalArgumentException("B1 pair requires separate key and trust stores");
        }
        B1Pair.Member peer = local == pair.driver ? pair.worker : pair.driver;
        var discovery = new DiscoveryConfig(SocketAddress.inetSocketAddress(local.discoveryPort(), B1Pair.HOST))
                .setDiscoveryType(DiscoveryType.TCP).setIps(List.of(peer.discoveryAddress()));
        var node = new CommunicationSpiConfig(SocketAddress.inetSocketAddress(local.nodePort(), B1Pair.HOST));
        for (CommunicationSpiConfig channel : List.of(discovery, node)) {
            // Configure the parent before materializing the cached client and server configs.
            channel.setRequirePeerAuthentication(true).setTrustAll(false).setClientAuth(ClientAuth.REQUIRE)
                    .setHostnameVerificationAlgorithm("HTTPS").setSsl(true);
            channel.setKeyStoreConfig(identity).setTrustStoreConfig(trust);
            channel.getClientConfig().setHostnameVerification(true);
        }
        return new ClusterConfig("approok-b1-pair").setClusterId(pair.clusterId)
                .setDiscoverySpiConfig(discovery).setCommunicationSpiConfig(node);
    }

    static String verifyChannel(TCPMessageSocket socket, B1Pair.Member local, B1Pair.Member peer,
                                boolean discovery) throws Exception {
        if (socket == null || !socket.isActive()) throw new IllegalStateException("Inactive B1 pair channel");
        var tls = socket.pipeline().get(SslHandler.class);
        if (tls == null || !tls.handshakeFuture().isSuccess()) {
            throw new IllegalStateException("B1 pair requires a completed TLS handshake");
        }
        var engine = tls.engine();
        boolean client = engine.getUseClientMode();
        int localPort = discovery ? local.discoveryPort() : local.nodePort();
        int peerPort = discovery ? peer.discoveryPort() : peer.nodePort();
        if (!B1Pair.HOST.equals(socket.localAddress().getAddress().getHostAddress())
                || !B1Pair.HOST.equals(socket.remoteAddress().getAddress().getHostAddress())
                || (client ? socket.remoteAddress().getPort() != peerPort : socket.localAddress().getPort() != localPort)
                || (client ? !"HTTPS".equals(engine.getSSLParameters().getEndpointIdentificationAlgorithm())
                           : !engine.getNeedClientAuth())) {
            throw new IllegalStateException("Unexpected B1 pair TLS endpoint");
        }
        var session = engine.getSession();
        verifyCertificate(session.getLocalCertificates(), local);
        verifyCertificate(session.getPeerCertificates(), peer);
        return session.getProtocol();
    }

    private static void verifyCertificate(Certificate[] chain, B1Pair.Member expected) throws Exception {
        if (chain == null || chain.length == 0 || !(chain[0] instanceof X509Certificate leaf)) {
            throw new IllegalStateException("Missing B1 pair certificate");
        }
        leaf.checkValidity();
        verifyNames(leaf.getSubjectAlternativeNames(), expected.identityUri());
    }

    static void verifyNames(Collection<List<?>> names, String expected) {
        boolean address = false;
        boolean member = false;
        if (names != null) {
            for (List<?> name : names) {
                if (name.size() < 2) continue;
                if (Integer.valueOf(7).equals(name.get(0)) && B1Pair.HOST.equals(name.get(1))) address = true;
                if (Integer.valueOf(6).equals(name.get(0)) && name.get(1) instanceof String uri
                        && uri.startsWith("urn:approok:cluster:")) {
                    if (member || !expected.equals(uri)) throw new IllegalStateException("Unexpected B1 pair identity");
                    member = true;
                }
            }
        }
        if (!address || !member) throw new IllegalStateException("Missing B1 pair IP or member SAN");
    }
}
