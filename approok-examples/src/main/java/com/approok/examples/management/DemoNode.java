package com.approok.examples.management;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.app.SecurityProfile;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.eventbus.EventBusConfig;
import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.json.JsonDecodeException;
import com.approok.core.json.JsonObject;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.telemetry.TelemetryConfig;
import com.approok.core.telemetry.AppRookTelemetry;
import com.approok.core.telemetry.AppRookTelemetryType;
import com.approok.core.type.DiscoveryType;
import com.approok.examples.support.ExampleSupport;
import com.approok.examples.support.LoopbackTls;
import com.approok.web.HttpUtil;
import com.approok.web.app.GatewayApplication;
import com.approok.web.app.RestAPIApplication;
import com.approok.web.config.GatewayConfig;
import com.approok.web.config.HttpClientConfig;
import com.approok.web.config.HttpDiscoveryServerConfig;
import com.approok.web.config.HttpServerConfig;
import com.approok.web.http.HttpRoutingContext;
import com.approok.web.http.discoveryV2.HttpDiscoveryV2;

import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;

/** Runs one loopback cluster node in the Management demo. */
public final class DemoNode {

    static final String HOST = "127.0.0.1";
    static final int LAST_PORT_OFFSET = 22;
    static final String PAYMENTS_CERTIFICATE = "payments-cert.pem";
    private static final String CLUSTER_NAME = "approok-management-demo";
    private static final String DISCOVERY_PATH = "/dsc";
    static final String EVENT_TOPIC = "demo.events.process";
    static final String SECONDARY_PERFORMANCE_TOPIC = "demo.events.performance-secondary";
    private static final String DISPATCH_EVENT = "order-dispatched";
    private static final int NETWORK_THREADS = 2;

    private DemoNode() {
    }

    /**
     * Deploys the selected role, signals readiness, then runs until standard input closes or receives {@code stop}.
     *
     * @param args the node role, first port in the demo's port range, and runtime directory
     */
    public static void main(String[] args) {
        int exitCode = 0;
        try {
            run(args);
        } catch (Exception failure) {
            failure.printStackTrace(System.err);
            exitCode = 1;
        }
        // This dedicated JVM also owns discovery TCP client threads that can outlive application shutdown.
        System.exit(exitCode);
    }

    private static void run(String[] args) throws Exception {
        if (args.length != 3) {
            throw new IllegalArgumentException("Use DemoNode <role> <base-port> <runtime-directory>");
        }
        Role role = Role.valueOf(args[0].toUpperCase(Locale.ROOT));
        int basePort = Integer.parseInt(args[1]);
        if (basePort < 1 || basePort > 65_535 - LAST_PORT_OFFSET) {
            throw new IllegalArgumentException("The base port must leave room for all demo ports");
        }
        Path runDirectory = Path.of(args[2]).toAbsolutePath().normalize();
        try (var tls = role == Role.PAYMENTS ? LoopbackTls.create(runDirectory.resolve("payments-tls")) : null) {
            if (tls != null) {
                tls.writeCertificatePem(runDirectory.resolve(PAYMENTS_CERTIFICATE));
            }
            run(role, basePort, runDirectory, tls);
        }
    }

    private static void run(Role role, int basePort, Path runDirectory, LoopbackTls tls) throws Exception {
        AppRookApplication app = createApplication(role, basePort, runDirectory, tls);
        app.setClusterConfig(clusterConfig(role, basePort));

        EventBusConfig eventBus = EventBusConfig.defaultConfig();
        eventBus.setExploreTimeout(1_500);
        eventBus.setTimeout(2_500);
        app.setEventBusConfig(eventBus);
        try (AutoCloseable shutdown = () -> stop(app)) {
            ExampleSupport.deploy(app);
            if (role == Role.DISCOVERY && !((HttpDiscoveryV2) app.cluster().getDiscoverySpi()).isActiveServer()) {
                throw new IllegalStateException("The demo discovery endpoint is already in use");
            }
            if (role == Role.EVENTBUS) {
                app.eventBus().consumer(EVENT_TOPIC, request -> processDispatch(app, request));
                if (performanceExercise()) {
                    app.eventBus().consumer(SECONDARY_PERFORMANCE_TOPIC, request -> processDispatch(app, request));
                }
            }
            try (var tcp = role.tcpOffset > 0 ? DemoTcp.listen(app, role.tcpPort(basePort)) : null;
                    DemoQueues queues = role == Role.EVENTBUS ? DemoQueues.start(app) : null;
                    DemoStreamTraffic stream = role == Role.MANAGEMENT
                            && Boolean.parseBoolean(System.getenv("APPROOK_DEMO_STREAM_TRAFFIC"))
                            ? DemoStreamTraffic.start(app, runDirectory) : null;
                    var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
                System.out.println("APPROOK_DEMO_READY " + role.nodeName());
                System.out.flush();
                exerciseGc(role);

                String command;
                while ((command = input.readLine()) != null && !"stop".equals(command)) {
                    // A child runs until the launcher closes its pipe or sends the stop command.
                }
            }
        }
    }

    private static void exerciseGc(Role role) {
        if (!List.of(Role.ORDERS, Role.INVENTORY).contains(role)
                || !role.nodeName().equals(System.getenv("APPROOK_DEMO_GC_EXERCISE"))) return;
        Thread.ofVirtual().name("demo-gc-exercise").start(() -> {
            try {
                for (int attempt = 0; attempt < 5; attempt++) {
                    Thread.sleep(Duration.ofSeconds(3));
                    System.gc();
                }
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        });
    }

    private static AppRookApplication createApplication(Role role, int basePort, Path runDirectory, LoopbackTls tls)
            throws Exception {
        AppRookConfig runtime = ExampleSupport.appRookConfig();
        // Every role uses plain HTTP discovery and TCP on the demo's loopback interface.
        runtime.setSecurityProfile(SecurityProfile.DEVELOPMENT);
        String telemetry = System.getenv(DemoTelemetryProfile.ENV);
        String name = role.nodeName();
        if (telemetry != null) {
            var settings = new JsonObject(telemetry);
            var uniqueIp = settings.getJsonObject("gatewayUniqueIp");
            if (uniqueIp != null && (role == Role.GATEWAY || role == Role.GATEWAY2)) {
                if (!uniqueIp.containsKey("gatewayId")) uniqueIp.put("gatewayId", name);
                String secondKey = System.getenv("APPROOK_DEMO_GATEWAY2_SOURCE_KEY_FILE");
                if (role == Role.GATEWAY2 && secondKey != null) uniqueIp.put("keyFile", secondKey);
                settings.put("gatewayUniqueIp", uniqueIp);
            }
            runtime.setTelemetryConfig(TelemetryConfig.of(settings));
        }
        Clock calendar = DemoCalendarClock.fromEnvironment();
        int httpPort = role.httpPort(basePort);
        return switch (role) {
            case DISCOVERY, EVENTBUS -> new EventBusApplication(name, runtime);
            case GATEWAY, GATEWAY2 -> gateway(name, runtime, httpPort, calendar);
            case ORDERS, INVENTORY, CATALOG, PAYMENTS, SHIPPING ->
                    new ServiceApplication(name, runtime, httpPort, tls);
            case AUTH -> DemoAuth.create(name, runtime, httpPort, runDirectory);
            case MANAGEMENT -> DemoManagement.create(DemoManagement.NODE_NAME, runtime, httpPort, runDirectory, calendar);
        };
    }

    private static ClusterConfig clusterConfig(Role role, int basePort) {
        var communication = new CommunicationSpiConfig(
                SocketAddress.inetSocketAddress(basePort + role.communicationOffset, HOST));
        communication.setConnectTimeout(1_000);
        communication.setMessageResponseTimeout(2_000);
        communication.getServerConfig().setWorkerThreads(NETWORK_THREADS);

        var discovery = new DiscoveryConfig().setDiscoveryType(DiscoveryType.HTTP);
        if (role == Role.DISCOVERY) {
            var endpoint = new HttpDiscoveryServerConfig().setHost(HOST).setPort(basePort).setRootPath(DISCOVERY_PATH);
            endpoint.setWorkerThreads(NETWORK_THREADS);
            discovery.setHttpDiscoveryServerConfig(endpoint);
        } else {
            discovery.setDiscoveryServerAddress("http://" + HOST + ":" + basePort + DISCOVERY_PATH + "/");
        }
        return new ClusterConfig(CLUSTER_NAME).setCommunicationSpiConfig(communication).setDiscoverySpiConfig(discovery);
    }

    private static GatewayApplication gateway(String name, AppRookConfig runtime, int port, Clock calendar) {
        var app = new GatewayApplication(name, runtime) {
            @Override public Clock telemetryCalendarClock() { return calendar; }
        };
        app.setEndPointConfig(httpEndpoint(port, "/api"));

        var client = new HttpClientConfig().setMaxConnectionsPerEndpoint(8).setMaxTotalConnections(24)
                .setAcquireTimeout(2_000).setRequestTimeout(6_000).setResponseBodyTimeout(4_000);
        client.setMaxPoolSizePerEndpoint(8);
        var gateway = GatewayConfig.getDefault();
        gateway.setProxyClientConfig(client);
        app.setGatewayConfig(gateway);
        return app;
    }

    private static HttpServerConfig httpEndpoint(int port, String rootPath) {
        var endpoint = new HttpServerConfig().setHost(HOST).setPort(port).setRootPath(rootPath);
        endpoint.setWorkerThreads(NETWORK_THREADS);
        return endpoint;
    }

    private static void processDispatch(AppRookApplication app, EventBusMessage request) {
        JsonObject event;
        try {
            event = request.getBodyAsJsonObject();
        } catch (JsonDecodeException invalidJson) {
            request.replyFail("Expected a JSON order-dispatched event");
            return;
        }
        if (event == null || !"orders".equals(event.getValue("service")) || !DISPATCH_EVENT.equals(event.getValue("event"))) {
            request.replyFail("Expected an order-dispatched event from orders");
            return;
        }

        if (performanceExercise() && event.getBoolean("demoPerformance", false)) {
            boolean fail = event.getBoolean("fail", false);
            boolean secondary = SECONDARY_PERFORMANCE_TOPIC.equals(request.getTopic());
            app.getWorkerEventLoopGroup().schedule(() -> {
                if (fail) request.replyFail("Demo performance exercise failure");
                else completeDispatch(app, request);
            }, secondary ? 8 : fail ? 105 : 40, TimeUnit.MILLISECONDS);
            return;
        }
        completeDispatch(app, request);
    }

    static boolean performanceExercise() { return Boolean.parseBoolean(System.getenv("APPROOK_DEMO_PERFORMANCE_EXERCISE")); }

    private static void completeDispatch(AppRookApplication app, EventBusMessage request) {
        JsonObject processed = new JsonObject().put("service", "orders")
                .put("event", DISPATCH_EVENT).put("processedBy", app.getName());
        publish(app, EVENT_TOPIC, AppRookTelemetryType.EVENTBUS, processed);
        request.replySuccess(processed);
    }

    private static void publish(AppRookApplication app, String id, AppRookTelemetryType type, JsonObject sample) {
        var telemetry = AppRookTelemetry.get(app);
        if (telemetry != null) {
            telemetry.publish(id, type.asEnum(), sample);
        }
    }

    private static void stop(AppRookApplication app) throws Exception {
        var telemetry = AppRookTelemetry.get(app);
        if (telemetry != null) {
            telemetry.stop();
        }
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
     * Provides endpoints and activity for a Management demo node.
     */
    private static final class ServiceApplication extends RestAPIApplication {

        private static final long serialVersionUID = 1L;

        private ServiceApplication(String name, AppRookConfig runtime, int port, LoopbackTls tls) {
            super(name, runtime);
            var endpoint = httpEndpoint(port, "/" + name);
            if (tls != null) {
                endpoint.setSsl(true);
                endpoint.setSslConfiguration(tls.serverConfig());
            }
            setEndPointConfig(endpoint);
        }

        @Override
        protected void configureRoutes() throws IOException {
            super.configureRoutes();
            getRouter().route(HttpMethod.GET, "/status").handler(this::status);
            if ("orders".equals(getName())) {
                getRouter().route(HttpMethod.GET, "/dispatch").handler(this::dispatch);
                if (performanceExercise()) {
                    getRouter().route(HttpMethod.GET, "/performance-lab").handler(this::performanceLab);
                    getRouter().route(HttpMethod.GET, "/performance-client-error").handler(ctx ->
                            HttpUtil.endResponse(ctx.response(), HttpResponseStatus.BAD_REQUEST, new JsonObject().put("status", "bad-input")));
                }
            }
        }

        private void status(HttpRoutingContext context) {
            JsonObject response = new JsonObject().put("service", getName()).put("status", "up");
            publish(this, getName() + ".status", AppRookTelemetryType.HTTP, response);
            HttpUtil.endResponse(context.response(), HttpResponseStatus.OK, response);
        }

        private void dispatch(HttpRoutingContext context) {
            dispatch(context, new JsonObject());
        }

        private void performanceLab(HttpRoutingContext context) {
            String topic = "true".equals(context.request().getParam("secondary")) ? SECONDARY_PERFORMANCE_TOPIC : EVENT_TOPIC;
            dispatch(context, new JsonObject().put("demoPerformance", true)
                    .put("fail", "true".equals(context.request().getParam("fail"))), topic);
        }

        private void dispatch(HttpRoutingContext context, JsonObject event) {
            dispatch(context, event, EVENT_TOPIC);
        }

        private void dispatch(HttpRoutingContext context, JsonObject event, String topic) {
            var request = new EventBusMessage(event.put("service", getName()).put("event", DISPATCH_EVENT)).setTopic(topic);
            request.setNodeId(id());
            // Resolve and call the remote consumer without queuing an unavailable request.
            eventBus().request(request, false, true, reply -> {
                HttpResponseStatus status = reply.succeeded() ? HttpResponseStatus.OK : HttpResponseStatus.SERVICE_UNAVAILABLE;
                JsonObject response = reply.succeeded() ? reply.getBodyAsJsonObject()
                        : new JsonObject().put("service", getName()).put("status", "eventbus-unavailable");
                publish(this, "orders.dispatch", AppRookTelemetryType.HTTP,
                        new JsonObject().put("service", getName()).put("statusCode", status.code()));
                context.response().getChannelContext().executor()
                        .execute(() -> HttpUtil.endResponse(context.response(), status, response));
            });
        }
    }

    /**
     * Chooses the services started by the demo process.
     */
    enum Role {
        DISCOVERY(0, 10),
        GATEWAY(1, 11),
        AUTH(2, 12),
        ORDERS(3, 13),
        INVENTORY(4, 14),
        EVENTBUS(-1, 15),
        MANAGEMENT(5, 16),
        GATEWAY2(6, 17),
        CATALOG(7, 18, 21),
        PAYMENTS(8, 19),
        SHIPPING(9, 20, LAST_PORT_OFFSET);

        private final int httpOffset;
        private final int communicationOffset;
        private final int tcpOffset;

        Role(int httpOffset, int communicationOffset) {
            this(httpOffset, communicationOffset, 0);
        }

        Role(int httpOffset, int communicationOffset, int tcpOffset) {
            this.httpOffset = httpOffset;
            this.communicationOffset = communicationOffset;
            this.tcpOffset = tcpOffset;
        }

        String nodeName() {
            return name().toLowerCase(Locale.ROOT);
        }

        int httpPort(int basePort) {
            return basePort + httpOffset;
        }

        int tcpPort(int basePort) {
            return basePort + tcpOffset;
        }
    }
}
