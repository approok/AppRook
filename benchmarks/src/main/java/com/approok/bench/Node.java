package com.approok.bench;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import com.approok.core.app.AppRookConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.SecurityProfile;
import com.approok.core.async.Future;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.eventbus.EventBusConfig;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.type.DiscoveryType;
import com.approok.web.config.HttpDiscoveryServerConfig;
import com.approok.web.http.discoveryV2.HttpDiscoveryV2;

/**
 * An AppRook EventBus runtime for a local driver or a cluster member.
 */
final class Node implements AutoCloseable {
    final EventBusApplication app;
    final String name;

    private Node(EventBusApplication app, String name) {
        this.app = app;
        this.name = name;
    }

    /** Common cluster options: --cluster, --host, --port, --context-threads, --worker-threads, --timeout-ms. */
    static Node create(Args a, String defaultName, boolean discoveryServer) throws Exception {
        String name = a.str("name", defaultName + "-" + UUID.randomUUID().toString().substring(0, 8));
        String host = a.str("host", "127.0.0.1");
        int port = a.integer("port", 0) == 0 ? freePort(host) : a.integer("port", 0);
        String cluster = a.str("cluster", "approok-bench");

        DiscoveryConfig discovery = new DiscoveryConfig();
        if (discoveryServer) {
            var endpoint = new HttpDiscoveryServerConfig().setHost(host).setPort(a.integer("http-port", 18080));
            discovery.setHttpDiscoveryServerConfig(endpoint);
        } else {
            discovery.setDiscoveryServerAddress(a.str("discovery"));
        }
        var cc = new ClusterConfig(cluster)
                .setDiscoverySpiConfig(discovery.setDiscoveryType(DiscoveryType.HTTP))
                .setCommunicationSpiConfig(new CommunicationSpiConfig(SocketAddress.inetSocketAddress(port, host)));
        return create(a, name, cc);
    }

    static Node createLocal(Args a) {
        return create(a, a.str("name", "driver-local"), null);
    }

    private static Node create(Args a, String name, ClusterConfig cluster) {
        return create(a, name, cluster, AppRookConfig.defaultConfig());
    }

    static Node createPair(Args a, String name, ClusterConfig cluster) {
        var rc = AppRookConfig.defaultConfig();
        rc.setSecurityProfile(SecurityProfile.PRODUCTION);
        return create(a, name, cluster, rc);
    }

    private static Node create(Args a, String name, ClusterConfig cluster, AppRookConfig rc) {
        int cpus = Runtime.getRuntime().availableProcessors();
        rc.setContextThreadCount(a.integer("context-threads", cpus));
        rc.setWorkerThreadCount(a.integer("worker-threads", cpus));

        var app = new EventBusApplication(name, rc);
        if (cluster != null) app.setClusterConfig(cluster);
        var ebc = EventBusConfig.defaultConfig();
        ebc.setTimeout(a.integer("timeout-ms", 60_000));
        app.setEventBusConfig(ebc);
        return new Node(app, name);
    }

    static String discoveryUrl(Args a) {
        var endpoint = new HttpDiscoveryServerConfig();
        return "http://" + a.str("host", "127.0.0.1") + ":" + a.integer("http-port", 18080) + endpoint.getRootPath() + "/";
    }

    Node deploy() throws Exception {
        CompletableFuture<Object> f = new CompletableFuture<>();
        app.deploy(r -> {
            if (r.succeeded()) f.complete(r.result());
            else f.completeExceptionally(r.cause());
        });
        f.get(60, TimeUnit.SECONDS);
        return this;
    }

    boolean isActiveDiscoveryServer() {
        return app.cluster().getDiscoverySpi() instanceof HttpDiscoveryV2 d && d.isActiveServer();
    }

    int memberCount() {
        return app.cluster() == null ? 1 : app.cluster().getAllNodes().size();
    }

    /** Waits until at least {@code n} members (including self) are visible. */
    void awaitMembers(int n, long timeoutMs) throws InterruptedException {
        long end = System.currentTimeMillis() + timeoutMs;
        while (memberCount() < n) {
            if (System.currentTimeMillis() > end) {
                throw new IllegalStateException("Only " + memberCount() + " of " + n + " members joined");
            }
            Thread.sleep(200);
        }
    }

    static <T> T await(Future<T> f, long seconds) throws Exception {
        CompletableFuture<T> c = new CompletableFuture<>();
        f.onComplete(r -> {
            if (r.succeeded()) c.complete(r.result());
            else c.completeExceptionally(r.cause());
        });
        return c.get(seconds, TimeUnit.SECONDS);
    }

    @Override
    public void close() {
        try {
            if (app.cluster() != null && app.cluster().getDiscoverySpi() instanceof HttpDiscoveryV2 d
                    && d.getHttpServer() != null) {
                await(d.getHttpServer().stopGracefully(), 10);
            }
        } catch (Exception ignored) {
        }
        try {
            CompletableFuture<Void> c = new CompletableFuture<>();
            app.stopApplication(r -> c.complete(null));
            c.get(10, TimeUnit.SECONDS);
        } catch (Exception ignored) {
        }
    }

    private static int freePort(String host) throws Exception {
        try (var s = new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName(host))) {
            return s.getLocalPort();
        }
    }
}
