package com.approok.examples.gateway;

import static com.approok.examples.gateway.GatewayExampleLauncher.awaitRoute;
import static com.approok.examples.gateway.GatewayExampleLauncher.configureCluster;
import static com.approok.examples.gateway.GatewayExampleLauncher.endpoint;
import static com.approok.examples.gateway.GatewayExampleLauncher.stop;

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookApplication;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.json.JsonObject;
import com.approok.examples.support.ExampleSupport;
import com.approok.web.HttpUtil;
import com.approok.web.app.GatewayApplication;
import com.approok.web.app.RestAPIApplication;
import com.approok.web.config.HttpDiscoveryServerConfig;
import com.approok.web.http.discoveryV2.HttpDiscoveryV2;

import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;

/**
 * Routes order requests through an AppRook gateway to two REST backends. The lesson
 * stops one backend's HTTP listener, verifies that its peer serves the traffic,
 * then restarts the listener and verifies that both backends answer again.
 */
public final class GatewayFailoverExample {

    private static final String CONFIG = "/examples/gateway/gateway.json";
    private static final String HOST = "127.0.0.1";
    private static final String GATEWAY_ROOT = "/api";
    private static final String ORDERS_ROOT = "/orders";
    private static final String STATUS_ROUTE = "/status";
    private static final String SERVICE_PATH = ORDERS_ROOT + STATUS_ROUTE;
    private static final String FIRST_BACKEND = "orders-a";
    private static final String SECOND_BACKEND = "orders-b";
    private static final Set<String> BACKENDS = Set.of(FIRST_BACKEND, SECOND_BACKEND);
    private static final int OUTAGE_REQUESTS = 12;

    private GatewayFailoverExample() {
    }

    /**
     * Starts an isolated loopback cluster, checks the baseline, failover and recovery
     * with real HTTP requests, and stops the example runtimes. Exits with status 1
     * if configuration, startup, verification or shutdown fails.
     *
     * @param args empty for bundled settings, or {@code -c --f <path>} for a JSON file
     *     with an {@code orderId}
     */
    public static void main(String[] args) {
        int exitCode = 0;
        try {
            String orderId = ExampleSupport.readConfig(CONFIG, args).getString("orderId");
            if (orderId == null || orderId.isBlank()) {
                throw new IllegalArgumentException("Set orderId to a non-blank string");
            }
            run(orderId);
        } catch (Exception failure) {
            failure.printStackTrace(System.err);
            exitCode = 1;
        }
        // HTTP discovery can leave peer TCP client threads running after the runtimes stop.
        System.exit(exitCode);
    }

    private static void run(String orderId) throws Exception {
        var ports = loopbackPorts();
        String cluster = "gateway-failover-" + UUID.randomUUID();
        var discoveryEndpoint = new HttpDiscoveryServerConfig().setHost(HOST).setPort(ports.discoveryHttp());
        discoveryEndpoint.setWorkerThreads(1);
        String discoveryUrl = "http://" + HOST + ":" + ports.discoveryHttp() + discoveryEndpoint.getRootPath() + "/";

        var discovery = new EventBusApplication("gateway-failover-discovery", ExampleSupport.appRookConfig());
        var first = new OrdersBackend(FIRST_BACKEND);
        var second = new OrdersBackend(SECOND_BACKEND);
        var gateway = new GatewayApplication("gateway-failover", ExampleSupport.appRookConfig());
        try (AutoCloseable stopDiscovery = () -> stop(discovery);
                AutoCloseable stopFirst = () -> stop(first);
                AutoCloseable stopSecond = () -> stop(second);
                AutoCloseable stopGateway = () -> stop(gateway);
                var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                        .proxy(HttpClient.Builder.NO_PROXY).connectTimeout(Duration.ofSeconds(3)).build()) {
            configureCluster(discovery, cluster, ports.discoveryTcp(),
                    new DiscoveryConfig().setHttpDiscoveryServerConfig(discoveryEndpoint));
            ExampleSupport.deploy(discovery);
            if (!((HttpDiscoveryV2) discovery.cluster().getDiscoverySpi()).isActiveServer()) {
                throw new IllegalStateException("Could not start discovery at " + discoveryUrl);
            }

            startBackend(first, cluster, ports.firstTcp(), discoveryUrl);
            startBackend(second, cluster, ports.secondTcp(), discoveryUrl);
            configureCluster(gateway, cluster, ports.gatewayTcp(),
                    new DiscoveryConfig().setDiscoveryServerAddress(discoveryUrl));
            gateway.setEndPointConfig(endpoint(GATEWAY_ROOT));
            ExampleSupport.deploy(gateway);

            awaitRoute(gateway, first.id(), SERVICE_PATH);
            awaitRoute(gateway, second.id(), SERVICE_PATH);
            String query = "?orderId=" + URLEncoder.encode(orderId, StandardCharsets.UTF_8);
            var listener = gateway.httpServerDiagnostics().sample(gateway.id(), null).listeners().getFirst();
            var target = URI.create("http://" + HOST + ":" + listener.boundAddress().port()
                    + GATEWAY_ROOT + SERVICE_PATH + query);
            var request = HttpRequest.newBuilder(target).timeout(Duration.ofSeconds(5)).GET().build();
            verifyFailover(gateway, first, second, client, request, orderId);
        }
        System.out.println("Gateway failover and recovery verified.");
    }

    private static void startBackend(OrdersBackend backend, String cluster, int port, String discoveryUrl)
            throws Exception {
        configureCluster(backend, cluster, port, new DiscoveryConfig().setDiscoveryServerAddress(discoveryUrl));
        backend.setEndPointConfig(endpoint(ORDERS_ROOT));
        ExampleSupport.deploy(backend);
    }

    private static void verifyFailover(GatewayApplication gateway, OrdersBackend first, OrdersBackend second,
            HttpClient client, HttpRequest request, String orderId) throws Exception {
        awaitBothBackends(client, request, orderId);
        System.out.println("Baseline verified: orders-a and orders-b both answered through the gateway.");

        int firstPort = first.getEndPointConfig().getPort();
        var listener = first.webServer();
        ExampleSupport.await(listener.stopGracefully());
        listener.getWorkerGroup().terminationFuture().get(8, TimeUnit.SECONDS);
        verifyListenerStopped(firstPort);
        var candidates = gateway.getRouteTable().candidates("GET", SERVICE_PATH, Set.of());
        if (candidates.size() != 1 || !second.id().equals(candidates.getFirst().node().id())) {
            throw new IllegalStateException("Expected orders-b to be the only gateway candidate while orders-a is stopped");
        }
        for (int i = 0; i < OUTAGE_REQUESTS; i++) {
            String backend = requestOrder(client, request, orderId);
            if (!SECOND_BACKEND.equals(backend)) {
                throw new IllegalStateException("Expected orders-b during the outage, received " + backend);
            }
        }
        System.out.printf("Failover verified: %d HTTP 200 responses from orders-b while orders-a was stopped.%n",
                OUTAGE_REQUESTS);

        ExampleSupport.<AppRookApplication>await(first::initEndPoint);
        if (first.getEndPointConfig().getPort() != firstPort) {
            throw new IllegalStateException("orders-a did not restart on its original HTTP port");
        }
        awaitRoute(gateway, first.id(), SERVICE_PATH);
        awaitBothBackends(client, request, orderId);
        System.out.printf("Recovery verified: orders-a and orders-b answered after orders-a restarted on port %d.%n",
                firstPort);
    }

    private static void verifyListenerStopped(int port) throws IOException {
        try (var socket = new Socket(Proxy.NO_PROXY)) {
            socket.connect(new InetSocketAddress(HOST, port), 1_000);
            throw new IllegalStateException("orders-a was still accepting direct connections on port " + port);
        } catch (ConnectException expected) {
            // A fresh connection to the withdrawn backend must be refused.
        }
    }

    private static void awaitBothBackends(HttpClient client, HttpRequest request, String orderId) throws Exception {
        var observed = new HashSet<String>();
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        do {
            observed.add(requestOrder(client, request, orderId));
            if (observed.equals(BACKENDS)) {
                return;
            }
            Thread.sleep(25);
        } while (System.nanoTime() - deadline < 0);
        throw new IllegalStateException("Expected responses from both backends, observed " + observed);
    }

    private static String requestOrder(HttpClient client, HttpRequest request, String orderId) throws Exception {
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != HttpResponseStatus.OK.code()) {
            throw new IllegalStateException("Gateway GET " + request.uri() + " returned HTTP " + response.statusCode());
        }
        var body = new JsonObject(response.body());
        String backend = body.getString("backend");
        if (backend == null || !BACKENDS.contains(backend)
                || !Map.of("backend", backend, "orderId", orderId, "status", "ready").equals(body.toMap())) {
            throw new IllegalStateException("Unexpected order status response " + response.body());
        }
        return backend;
    }

    private static Ports loopbackPorts() throws IOException {
        var loopback = InetAddress.getByName(HOST);
        try (var discoveryHttp = new ServerSocket(0, 1, loopback);
                var discoveryTcp = new ServerSocket(0, 1, loopback);
                var first = new ServerSocket(0, 1, loopback);
                var second = new ServerSocket(0, 1, loopback);
                var gateway = new ServerSocket(0, 1, loopback)) {
            return new Ports(discoveryHttp.getLocalPort(), discoveryTcp.getLocalPort(), first.getLocalPort(),
                    second.getLocalPort(), gateway.getLocalPort());
        }
    }

    private record Ports(int discoveryHttp, int discoveryTcp, int firstTcp, int secondTcp, int gatewayTcp) {
    }

    private static final class OrdersBackend extends RestAPIApplication {
        private static final long serialVersionUID = 1L;

        private final String backend;

        private OrdersBackend(String backend) {
            super(backend, ExampleSupport.appRookConfig());
            this.backend = backend;
        }

        @Override
        protected void configureRoutes() throws IOException {
            super.configureRoutes();
            getRouter().route(HttpMethod.GET, STATUS_ROUTE).handler(context -> {
                var body = new JsonObject().put("backend", backend)
                        .put("orderId", context.request().getParam("orderId")).put("status", "ready");
                HttpUtil.endResponse(context.response(), HttpResponseStatus.OK, body);
            });
        }
    }
}
