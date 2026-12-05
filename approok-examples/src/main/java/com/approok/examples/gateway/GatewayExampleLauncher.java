package com.approok.examples.gateway;

import static com.approok.core.documentation.ChannelDocument.FieldLocation.QUERY;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookApplication;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.documentation.ChannelDocument;
import com.approok.core.json.JsonObject;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.type.DiscoveryType;
import com.approok.examples.support.ExampleSupport;
import com.approok.web.HttpUtil;
import com.approok.web.app.GatewayApplication;
import com.approok.web.app.RestAPIApplication;
import com.approok.web.config.GatewayConfig;
import com.approok.web.config.HttpDiscoveryServerConfig;
import com.approok.web.config.HttpServerConfig;
import com.approok.web.http.HttpProxyRoutingException;
import com.approok.web.http.discoveryV2.HttpDiscoveryV2;

import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;

/** Discovers, documents and withdraws an AppRook REST route through a running gateway. */
public final class GatewayExampleLauncher {
    private static final String CONFIG = "/examples/gateway/gateway.json";
    private static final String HOST = "127.0.0.1";
    private static final String SERVICE_ROOT = "/orders";
    private static final String STATUS_NAME = "order-status";
    private static final String STATUS_ROUTE = "/status";
    private static final String SERVICE_PATH = SERVICE_ROOT + STATUS_ROUTE;
    private static final String GATEWAY_ROOT = "/api";

    private GatewayExampleLauncher() {
    }

    /**
     * Starts HTTP discovery, an orders service, and a gateway in one JVM. Waits for the
     * advertised route and verifies its HTTP response and OpenAPI operation. Withdraws the
     * route and checks that the gateway stops forwarding and documenting it.
     * Exits with status 1 if configuration, startup, verification, or shutdown fails.
     *
     * @param args empty to use the bundled settings, or {@code -c --f <path>} for a JSON file
     */
    public static void main(String[] args) {
        int exitCode = 0;
        try {
            var settings = ExampleSupport.readConfig(CONFIG, args);
            String orderId = settings.getString("orderId");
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
        String clusterName = "gateway-example-" + UUID.randomUUID();
        var discoveryEndpoint = new HttpDiscoveryServerConfig().setHost(HOST).setPort(ports.discoveryHttp());
        discoveryEndpoint.setWorkerThreads(1);
        String discoveryUrl = "http://" + HOST + ":" + ports.discoveryHttp() + discoveryEndpoint.getRootPath() + "/";

        var discovery = new EventBusApplication("gateway-example-discovery", ExampleSupport.appRookConfig());
        var orders = new OrdersApplication();
        var gateway = new GatewayApplication("gateway-example", ExampleSupport.appRookConfig());
        try (AutoCloseable stopDiscovery = () -> stop(discovery);
                AutoCloseable stopOrders = () -> stop(orders);
                AutoCloseable stopGateway = () -> stop(gateway)) {
            configureCluster(discovery, clusterName, ports.discoveryTcp(),
                    new DiscoveryConfig().setHttpDiscoveryServerConfig(discoveryEndpoint));
            ExampleSupport.deploy(discovery);
            if (!((HttpDiscoveryV2) discovery.cluster().getDiscoverySpi()).isActiveServer()) {
                throw new IllegalStateException("Could not start this example's discovery server at " + discoveryUrl);
            }

            configureCluster(orders, clusterName, ports.ordersTcp(),
                    new DiscoveryConfig().setDiscoveryServerAddress(discoveryUrl));
            orders.setEndPointConfig(endpoint(SERVICE_ROOT));
            ExampleSupport.deploy(orders);

            configureCluster(gateway, clusterName, ports.gatewayTcp(),
                    new DiscoveryConfig().setDiscoveryServerAddress(discoveryUrl));
            gateway.setEndPointConfig(endpoint(GATEWAY_ROOT));
            var gatewayConfig = GatewayConfig.getDefault();
            gatewayConfig.setOpenApiEnabled(true);
            gatewayConfig.setSwaggerUiEnabled(true);
            gateway.setGatewayConfig(gatewayConfig);
            ExampleSupport.deploy(gateway);

            awaitRoute(gateway, orders.id(), SERVICE_PATH);
            System.out.println("Gateway discovered GET " + SERVICE_PATH + " on " + orders.name());

            var listener = gateway.httpServerDiagnostics().sample(gateway.id(), null).listeners().getFirst();
            verifyRouteLifecycle(listener.boundAddress().port(), orderId, orders);
        }
        System.out.println("Gateway request and REST response verified");
    }

    static void configureCluster(AppRookApplication app, String name, int port, DiscoveryConfig discovery) {
        var communication = new CommunicationSpiConfig(SocketAddress.inetSocketAddress(port, HOST));
        app.setClusterConfig(new ClusterConfig(name)
                .setDiscoverySpiConfig(discovery.setDiscoveryType(DiscoveryType.HTTP))
                .setCommunicationSpiConfig(communication));
    }

    static HttpServerConfig endpoint(String root) {
        var config = HttpServerConfig.of(HOST, 0, root);
        config.setWorkerThreads(1);
        return config;
    }

    static void awaitRoute(GatewayApplication gateway, String nodeId, String servicePath) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            try {
                var candidates = gateway.getRouteTable().candidates("GET", servicePath, Set.of());
                if (candidates.stream().anyMatch(candidate -> nodeId.equals(candidate.node().id()))) {
                    return;
                }
            } catch (HttpProxyRoutingException pending) {
                if (!HttpResponseStatus.NOT_FOUND.equals(pending.status())
                        && !HttpResponseStatus.SERVICE_UNAVAILABLE.equals(pending.status())) {
                    throw pending;
                }
            }
            Thread.sleep(25);
        }
        throw new IllegalStateException("The gateway did not receive the advertised GET " + servicePath + " route");
    }

    private static void verifyRouteLifecycle(int port, String orderId, OrdersApplication orders) throws Exception {
        String query = "?orderId=" + URLEncoder.encode(orderId, StandardCharsets.UTF_8);
        String target = GATEWAY_ROOT + SERVICE_PATH + query;
        try (var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .proxy(HttpClient.Builder.NO_PROXY).connectTimeout(Duration.ofSeconds(3)).build()) {
            var response = get(client, port, target);
            if (response.statusCode() != HttpResponseStatus.OK.code()) {
                throw new IllegalStateException("Gateway GET " + target + " returned HTTP " + response.statusCode());
            }
            var expected = Map.of("service", "orders", "orderId", orderId, "status", "ready");
            if (!expected.equals(new JsonObject(response.body()).toMap())) {
                throw new IllegalStateException("The gateway returned an unexpected orders response");
            }
            System.out.printf("Gateway GET %s -> 200 OK %s%n", target, response.body());

            String publishedPath = GATEWAY_ROOT + SERVICE_PATH;
            var operation = openApiPaths(client, port).getJsonObject(publishedPath);
            var swagger = get(client, port, "/swagger-ui/");
            if (operation == null || operation.getJsonObject("get") == null
                    || swagger.statusCode() != 200 || !swagger.body().contains("AppRook Gateway API")) {
                throw new IllegalStateException("Expected the order status operation and the Gateway Swagger UI");
            }
            System.out.println("Gateway OpenAPI and Swagger UI verified");

            ExampleSupport.await(orders.getRouter().removeRouteAsync(STATUS_NAME));
            awaitWithdrawal(client, port, target, publishedPath);
            System.out.println("Gateway withdrawal verified: 404 and route removed from OpenAPI");
        }
    }

    private static void awaitWithdrawal(HttpClient client, int port, String target, String path) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        do {
            int status = get(client, port, target).statusCode();
            if (status == 404 && !openApiPaths(client, port).containsKey(path)) {
                return;
            }
            if (status != 404 && status != 503) {
                throw new IllegalStateException("Expected the route to be unavailable after withdrawal, received HTTP " + status);
            }
            // The gateway can still be waiting for the revised route catalog.
            Thread.sleep(50);
        } while (System.nanoTime() < deadline);
        throw new IllegalStateException("The withdrawn route should return 404 and disappear from OpenAPI");
    }

    private static JsonObject openApiPaths(HttpClient client, int port) throws IOException, InterruptedException {
        var response = get(client, port, "/openapi.json");
        if (response.statusCode() != 200) {
            throw new IOException("Expected the Gateway OpenAPI document, received HTTP " + response.statusCode());
        }
        return new JsonObject(response.body()).getJsonObject("paths");
    }

    private static HttpResponse<String> get(HttpClient client, int port, String target)
            throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create("http://" + HOST + ":" + port + target))
                .timeout(Duration.ofSeconds(5)).GET().build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static Ports loopbackPorts() throws IOException {
        var loopback = InetAddress.getByName(HOST);
        // Select distinct ports for the discovery URL and advertised cluster TCP addresses.
        try (var http = new ServerSocket(0, 1, loopback);
                var discovery = new ServerSocket(0, 1, loopback);
                var orders = new ServerSocket(0, 1, loopback);
                var gateway = new ServerSocket(0, 1, loopback)) {
            return new Ports(http.getLocalPort(), discovery.getLocalPort(), orders.getLocalPort(), gateway.getLocalPort());
        }
    }

    static void stop(AppRookApplication app) throws Exception {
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

    /**
     * Holds the local ports used by the gateway and example backend.
     */
    private record Ports(int discoveryHttp, int discoveryTcp, int ordersTcp, int gatewayTcp) {
    }

    /**
     * Registers the sample order routes behind the gateway.
     */
    private static final class OrdersApplication extends RestAPIApplication {
        private static final long serialVersionUID = 1L;

        private OrdersApplication() {
            super("gateway-example-orders", ExampleSupport.appRookConfig());
        }

        @Override
        protected void configureRoutes() throws IOException {
            super.configureRoutes();
            var document = ChannelDocument.builder("Get order status")
                    .input(input -> input.parameter(QUERY, "orderId", String.class, false, "Order identifier"))
                    .response("200", "Order status returned")
                    .build();
            getRouter().route(STATUS_NAME, STATUS_ROUTE, HttpMethod.GET).document(document, true).handler(context -> {
                var response = new JsonObject().put("service", "orders")
                        .put("orderId", context.request().getParam("orderId")).put("status", "ready");
                HttpUtil.endResponse(context.response(), HttpResponseStatus.OK, response);
            });
        }
    }
}
