package com.approok.examples.cache;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.UUID;

import com.approok.cache.AppRookCache;
import com.approok.cache.Cache;
import com.approok.cache.CacheConfig;
import com.approok.cache.CacheGroup;
import com.approok.cache.query.aggregate.AggregateOptions;
import com.approok.cache.query.aggregate.ScalarAggregateResult;
import com.approok.cache.query.eval.EvalResult;
import com.approok.cache.query.expr.Q;
import com.approok.core.app.EventBusApplication;
import com.approok.core.async.Promise;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.type.CacheMode;
import com.approok.core.type.DiscoveryType;
import com.approok.examples.support.ExampleSupport;
import com.approok.web.config.HttpDiscoveryServerConfig;
import com.approok.web.http.discoveryV2.HttpDiscoveryV2;

/** Writes and queries a partitioned AppRook cache over a loopback cluster. */
public final class DistributedCacheExample {
    private static final String HOST = "127.0.0.1";
    private static final String STORE_NODE = "cache-store";
    private static final String CACHE_NAME = "stock";

    private DistributedCacheExample() {
    }

    /**
     * Starts three independent AppRook runtimes in one JVM. An HTTP discovery server
     * coordinates membership, the cache store writes inventory, and a separate client
     * queries rows and a scalar count over the cluster connection. Exits with status 1 if startup,
     * verification, or shutdown fails.
     *
     * @param args unused command-line arguments
     */
    public static void main(String[] args) {
        int exitCode = 0;
        try {
            run();
        } catch (Exception failure) {
            failure.printStackTrace(System.err);
            exitCode = 1;
        }
        // Discovery can leave peer TCP client threads running after the runtimes stop.
        System.exit(exitCode);
    }

    private static void run() throws Exception {
        var ports = loopbackPorts();
        var endpoint = new HttpDiscoveryServerConfig().setHost(HOST).setPort(ports.discoveryHttp());
        endpoint.setWorkerThreads(1);
        String discoveryUrl = "http://" + HOST + ":" + ports.discoveryHttp() + endpoint.getRootPath() + "/";
        String clusterName = "distributed-cache-example-" + UUID.randomUUID();

        try (var discovery = member("discovery-server", clusterName, ports.discoveryTcp(),
                        new DiscoveryConfig().setHttpDiscoveryServerConfig(endpoint));
                var store = member(STORE_NODE, clusterName, ports.storeTcp(),
                        new DiscoveryConfig().setDiscoveryServerAddress(discoveryUrl));
                var client = member("cache-client", clusterName, ports.clientTcp(),
                        new DiscoveryConfig().setDiscoveryServerAddress(discoveryUrl))) {
            ExampleSupport.deploy(discovery.app());
            var httpDiscovery = (HttpDiscoveryV2) discovery.app().cluster().getDiscoverySpi();
            if (!httpDiscovery.isActiveServer()) {
                throw new IllegalStateException("Could not start this example's HTTP discovery server at " + discoveryUrl);
            }
            System.out.println("HTTP discovery is listening at " + discoveryUrl);

            ExampleSupport.deploy(store.app());
            writeInventory(store.app());

            // The new member receives the cache descriptor when it joins the cluster.
            ExampleSupport.deploy(client.app());
            verifyQuery(client.app());
        }
        System.out.println("Distributed cache example verified");
    }

    private static void writeInventory(EventBusApplication app) throws Exception {
        var config = new CacheConfig<Integer>(CACHE_NAME)
                .setCacheMode(CacheMode.PARTITIONED)
                .setStoreGroup(CacheGroup.nodeName(STORE_NODE));
        config.setValueType(Integer.class);
        Promise<Cache<Integer>> created = Promise.promise();
        app.caching().createOrGetCache(config, created::complete);
        var stock = ExampleSupport.await(created.future());

        ExampleSupport.await(stock.put("pencils", 3));
        ExampleSupport.await(stock.put("notebooks", 12));
        System.out.println("Cache store wrote pencils=3 and notebooks=12");
    }

    private static void verifyQuery(EventBusApplication app) throws Exception {
        AppRookCache<Integer> stock = app.caching().cache(CACHE_NAME);
        if (stock == null) {
            throw new IllegalStateException("The cache client did not receive the stock cache descriptor");
        }

        var lowStock = Q.val().lt(5).end();
        var result = ExampleSupport.<EvalResult<Integer>>await(handler -> stock.query(lowStock, handler));
        var rows = result.getEntries();
        if (result.getTotalInStore() != 2 || rows.size() != 1
                || !"pencils".equals(rows.getFirst().getKey()) || !Integer.valueOf(3).equals(rows.getFirst().getValue())) {
            throw new IllegalStateException("Expected pencils=3 as the only low-stock row out of two stored entries");
        }
        if (!stock.store().isEmpty()) {
            throw new IllegalStateException("Expected the cache client's local store to be empty");
        }
        System.out.printf("Cache client queried %s=%d and holds %d local entries%n",
                rows.getFirst().getKey(), rows.getFirst().getValue(), stock.store().size());

        var count = ExampleSupport.<ScalarAggregateResult>await(handler ->
                stock.aggregate(Q.val().lt(5).end().count(), new AggregateOptions(), handler));
        if (count.getValue() != 1) {
            throw new IllegalStateException("Expected the remote store to count one low-stock entry");
        }
        System.out.println("Cache store returned a scalar low-stock count of " + count.getValue());
    }

    private static Member member(String name, String clusterName, int port, DiscoveryConfig discovery) {
        var communication = new CommunicationSpiConfig(SocketAddress.inetSocketAddress(port, HOST));
        var cluster = new ClusterConfig(clusterName)
                .setDiscoverySpiConfig(discovery.setDiscoveryType(DiscoveryType.HTTP))
                .setCommunicationSpiConfig(communication);

        var app = new EventBusApplication(name, ExampleSupport.appRookConfig());
        app.setClusterConfig(cluster);
        return new Member(app);
    }

    private static Ports loopbackPorts() throws IOException {
        var loopback = InetAddress.getByName(HOST);
        // Hold all four sockets together while selecting distinct ports for the advertised addresses.
        try (var http = new ServerSocket(0, 1, loopback);
                var discovery = new ServerSocket(0, 1, loopback);
                var store = new ServerSocket(0, 1, loopback);
                var client = new ServerSocket(0, 1, loopback)) {
            return new Ports(http.getLocalPort(), discovery.getLocalPort(), store.getLocalPort(), client.getLocalPort());
        }
    }

    /**
     * Holds the listener ports used by the cache example's cluster.
     */
    private record Ports(int discoveryHttp, int discoveryTcp, int storeTcp, int clientTcp) {
    }

    /**
     * Associates a sample cluster member with its runtime.
     */
    private record Member(EventBusApplication app) implements AutoCloseable {
        @Override
        public void close() throws Exception {
            try {
                if (app.cluster() != null) {
                    try {
                        if (app.cluster().getDiscoverySpi() instanceof HttpDiscoveryV2 discovery
                                && discovery.getHttpServer() != null) {
                            ExampleSupport.await(discovery.getHttpServer().stopGracefully());
                        }
                    } finally {
                        ExampleSupport.<Void>await(app::stopApplication);
                    }
                }
            } finally {
                ExampleSupport.shutdown(app);
            }
        }
    }
}
