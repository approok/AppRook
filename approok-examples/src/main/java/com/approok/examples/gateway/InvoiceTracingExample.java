package com.approok.examples.gateway;

import static com.approok.examples.gateway.GatewayExampleLauncher.awaitRoute;
import static com.approok.examples.gateway.GatewayExampleLauncher.configureCluster;
import static com.approok.examples.gateway.GatewayExampleLauncher.endpoint;
import static com.approok.examples.gateway.GatewayExampleLauncher.stop;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookApplication;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.log.EventBusLogOutputConfig;
import com.approok.core.log.EventBusLogOutputProvider;
import com.approok.core.log.Log;
import com.approok.core.log.Logger;
import com.approok.core.telemetry.TraceContext;
import com.approok.core.type.LogLevel;
import com.approok.examples.support.ExampleSupport;
import com.approok.log.LoggerApplication;
import com.approok.log.config.LoggerConfig;
import com.approok.observability.HealthCheckProvider;
import com.approok.observability.OpenTelemetryTracingProvider;
import com.approok.observability.PrometheusMetricsProvider;
import com.approok.web.HttpUtil;
import com.approok.web.app.GatewayApplication;
import com.approok.web.app.RestAPIApplication;
import com.approok.web.config.GatewayConfig;
import com.approok.web.config.HttpDiscoveryServerConfig;

import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;

/** Sends one invoice request through a real gateway, REST service, remote worker and Log Service. */
public final class InvoiceTracingExample {
    private static final String HOST = "127.0.0.1";
    private static final String TOPIC = "invoices.import";
    private static final String MESSAGE = "Started the invoice import";
    private static final Duration WAIT = Duration.ofSeconds(8);

    private InvoiceTracingExample() {}

    /**
     * Runs the bundled profile or a replacement selected with {@code -c --f <path>}.
     *
     * @param args the command-line arguments
     */
    public static void main(String[] args) {
        int status = 0;
        try {
            run(ExampleSupport.readConfig("/examples/observability/invoice-tracing.json", args));
        } catch (Exception failure) {
            failure.printStackTrace(System.err);
            status = 1;
        }
        // With HTTP discovery, the embedded cluster can retain peer client threads at shutdown.
        System.exit(status);
    }

    private static void run(JsonObject settings) throws Exception {
        var tracing = settings.getJsonObject("tracingConfig");
        var loggerConfig = LoggerConfig.of(settings.getJsonObject("loggerConfig"));
        if (tracing == null || !Boolean.TRUE.equals(tracing.getValue("enabled")) || loggerConfig.getOtlp() == null) {
            throw new IllegalArgumentException("Set tracingConfig.enabled and configure loggerConfig.otlp for the invoice trace demo");
        }
        Ports ports = loopbackPorts();
        String cluster = "invoice-tracing-" + UUID.randomUUID();
        String trackingId = UUID.randomUUID().toString();
        var discoveryEndpoint = new HttpDiscoveryServerConfig().setHost(HOST).setPort(ports.discoveryHttp());
        discoveryEndpoint.setWorkerThreads(1);
        String discoveryUrl = "http://" + HOST + ":" + ports.discoveryHttp() + discoveryEndpoint.getRootPath() + "/";
        var discovery = new EventBusApplication("invoice-tracing-discovery", ExampleSupport.appRookConfig());
        var logs = new LoggerApplication("invoice-log-service", ExampleSupport.appRookConfig());
        var worker = new EventBusApplication("invoice-eventbus", ExampleSupport.appRookConfig());
        var service = new InvoiceService();
        var gateway = new GatewayApplication("invoice-gateway", ExampleSupport.appRookConfig());

        try (AutoCloseable stopDiscovery = () -> stop(discovery);
                AutoCloseable stopLogs = () -> stopHttp(logs);
                AutoCloseable stopWorker = () -> stop(worker);
                AutoCloseable stopService = () -> stopHttp(service);
                AutoCloseable stopGateway = () -> stopHttp(gateway);
                var gatewayTracing = OpenTelemetryTracingProvider.start(gateway, tracing);
                var serviceTracing = OpenTelemetryTracingProvider.start(service, tracing);
                var workerTracing = OpenTelemetryTracingProvider.start(worker, tracing);
                var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                        .proxy(HttpClient.Builder.NO_PROXY).connectTimeout(Duration.ofSeconds(3)).build()) {
            configureCluster(discovery, cluster, ports.discoveryTcp(), new DiscoveryConfig().setHttpDiscoveryServerConfig(discoveryEndpoint));
            ExampleSupport.deploy(discovery);

            configureCluster(logs, cluster, ports.logs(), new DiscoveryConfig().setDiscoveryServerAddress(discoveryUrl));
            logs.setEndPointConfig(endpoint("/log"));
            logs.setLoggerConfig(loggerConfig);
            ExampleSupport.deploy(logs);

            configureCluster(worker, cluster, ports.worker(), new DiscoveryConfig().setDiscoveryServerAddress(discoveryUrl));
            ExampleSupport.deploy(worker);
            var invoiceLogger = Logger.create().addLogOutputProvider(new EventBusLogOutputProvider(worker,
                    new EventBusLogOutputConfig(loggerConfig.getAnnounceAddress())));
            worker.eventBus().consumer(TOPIC, message -> {
                var log = new Log(LogLevel.INFO, MESSAGE);
                log.setTrackingId(trackingId);
                invoiceLogger.log(log);
                message.replySuccess(new JsonObject().put("traceparent", log.getTraceparent()).put("processedBy", worker.id()));
            });

            configureCluster(service, cluster, ports.service(), new DiscoveryConfig().setDiscoveryServerAddress(discoveryUrl));
            service.setEndPointConfig(endpoint("/invoices"));
            ExampleSupport.deploy(service);

            configureCluster(gateway, cluster, ports.gateway(), new DiscoveryConfig().setDiscoveryServerAddress(discoveryUrl));
            gateway.setEndPointConfig(endpoint("/api"));
            gateway.setGatewayConfig(GatewayConfig.getDefault());
            ExampleSupport.deploy(gateway);
            awaitRoute(gateway, service.id(), "/invoices/import");

            var gatewaySettings = settings.getJsonObject("gateway");
            var httpSettings = settings.getJsonObject("httpService");
            var workerSettings = settings.getJsonObject("worker");
            try (var gatewayMetrics = startMetrics(gateway, gatewaySettings);
                    var httpMetrics = startMetrics(service, httpSettings);
                    var workerMetrics = startMetrics(worker, workerSettings);
                    var httpHealth = startHealth(service, httpSettings, service::isAcceptingHttpTraffic);
                    var workerHealth = startHealth(worker, workerSettings, () -> true)) {
                String gatewayUrl = "http://" + HOST + ":" + listenerPort(gateway) + "/api/invoices/import";
                BufferedReader console = null;
                if (settings.getBoolean("interactive", false)) {
                    console = new BufferedReader(new InputStreamReader(System.in));
                    System.out.println("INVOICE_URL=" + gatewayUrl);
                    System.out.println("Press Enter to submit one invoice.");
                    if (console.readLine() == null) throw new IOException("Console input closed before the invoice was submitted");
                }

                var request = HttpRequest.newBuilder(URI.create(gatewayUrl)).timeout(WAIT);
                String parent = settings.getString("traceparent");
                if (parent != null) request.header(TraceContext.HEADER, parent);
                var response = new JsonObject(get(client, request.build()));
                String traceparent = TraceContext.normalize(response.getString("traceparent"));
                if (traceparent == null || !worker.id().equals(response.getString("processedBy"))) {
                    throw new IllegalStateException("Expected a trace from the remote invoice EventBus consumer");
                }
                if (TraceContext.normalize(parent) != null && !traceparent.substring(3, 35).equals(parent.substring(3, 35))) {
                    throw new IllegalStateException("The caller's trace ID was lost");
                }
                awaitLog(client, logs, trackingId, traceparent);
                boolean gatewayFlushed = gatewayTracing.flush(WAIT);
                boolean serviceFlushed = serviceTracing.flush(WAIT);
                boolean workerFlushed = workerTracing.flush(WAIT);
                System.out.println("APPROOK_TRACE_ID=" + traceparent.substring(3, 35));
                System.out.println("APPROOK_LOG_SPAN_ID=" + traceparent.substring(36, 52));
                System.out.println("Gateway HTTP 200 · remote EventBus and Log Service correlation verified");
                System.out.println("Span flush results: " + gatewayFlushed + ", " + serviceFlushed + ", " + workerFlushed);
                if (console != null) {
                    System.out.println("Press Enter to stop the example.");
                    console.readLine();
                }
            }
        }
    }

    private static PrometheusMetricsProvider startMetrics(AppRookApplication runtime, JsonObject nodeSettings) throws IOException {
        var metrics = enabledConfig(nodeSettings, "metricsConfig");
        return metrics == null ? null : PrometheusMetricsProvider.start(runtime, metrics);
    }

    private static HealthCheckProvider startHealth(AppRookApplication runtime, JsonObject nodeSettings,
            BooleanSupplier endpointReady) throws IOException {
        var health = enabledConfig(nodeSettings, "healthConfig");
        if (health == null) return null;
        var provider = HealthCheckProvider.start(runtime, health, endpointReady);
        provider.deployed();
        return provider;
    }

    private static JsonObject enabledConfig(JsonObject nodeSettings, String name) {
        if (nodeSettings == null) return null;
        var config = nodeSettings.getJsonObject(name);
        return config != null && config.getBoolean("enabled", false) ? config : null;
    }

    private static void awaitLog(HttpClient client, LoggerApplication logs, String trackingId, String traceparent) throws Exception {
        var query = HttpRequest.newBuilder(URI.create("http://" + HOST + ":" + listenerPort(logs)
                + "/log/allLogs?cached=true&trackingId=" + trackingId)).timeout(WAIT).build();
        long deadline = System.nanoTime() + WAIT.toNanos();
        while (System.nanoTime() < deadline) {
            var records = new JsonArray(get(client, query));
            var stats = logs.getOtlpLogExportStats();
            if (records.size() == 1 && traceparent.equals(records.getJsonObject(0).getString("traceparent"))
                    && stats.accepted() + stats.dropped() > 0) {
                System.out.println(stats);
                return;
            }
            Thread.sleep(25);
        }
        throw new IllegalStateException("The correlated invoice log did not reach the Log Service");
    }

    private static String get(HttpClient client, HttpRequest request) throws IOException, InterruptedException {
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) throw new IllegalStateException(request.uri() + " returned " + response.statusCode());
        return response.body();
    }

    private static int listenerPort(com.approok.core.Context runtime) {
        return runtime.httpServerDiagnostics().sample(runtime.id(), null).listeners().getFirst().boundAddress().port();
    }

    private static Ports loopbackPorts() throws IOException {
        var loopback = InetAddress.getByName(HOST);
        try (var discoveryHttp = new ServerSocket(0, 1, loopback);
                var discoveryTcp = new ServerSocket(0, 1, loopback);
                var logs = new ServerSocket(0, 1, loopback);
                var worker = new ServerSocket(0, 1, loopback);
                var service = new ServerSocket(0, 1, loopback);
                var gateway = new ServerSocket(0, 1, loopback)) {
            return new Ports(discoveryHttp.getLocalPort(), discoveryTcp.getLocalPort(), logs.getLocalPort(),
                    worker.getLocalPort(), service.getLocalPort(), gateway.getLocalPort());
        }
    }

    /**
     * Holds the local ports used to exercise the invoice tracing path.
     */
    private record Ports(int discoveryHttp, int discoveryTcp, int logs, int worker, int service, int gateway) {}

    private static void stopHttp(com.approok.web.app.AbstractWebApplication application) throws Exception {
        try {
            if (application instanceof RestAPIApplication rest && rest.webServer() != null) {
                ExampleSupport.await(rest.webServer().stopGracefully());
                rest.webServer().getWorkerGroup().terminationFuture().get(8, TimeUnit.SECONDS);
            }
        } finally {
            stop(application);
        }
    }

    /**
     * Handles the sample invoice request that generates trace spans.
     */
    private static final class InvoiceService extends RestAPIApplication {
        InvoiceService() { super("invoice-http", ExampleSupport.appRookConfig()); }

        @Override
        protected void configureRoutes() throws IOException {
            super.configureRoutes();
            getRouter().route(HttpMethod.GET, "/import").handler(http -> runOnWorker(ignored -> {
                var request = new EventBusMessage(new JsonObject().put("invoice", "demo")).setTopic(TOPIC);
                eventBus().request(request, reply -> {
                    if (reply.succeeded()) HttpUtil.endResponse(http.response(), HttpResponseStatus.OK, reply.getBodyAsJsonObject());
                    else HttpUtil.endResponse(http.response(), HttpResponseStatus.BAD_GATEWAY, "Invoice worker failed");
                });
            }));
        }
    }
}
