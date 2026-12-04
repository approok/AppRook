package com.approok.examples.management;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.eventbus.ConsumerDiagnostics;
import com.approok.core.json.JsonObject;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.type.DiscoveryType;
import com.approok.examples.management.ManagementDemoTelemetryHealthIT.Api;
import com.approok.examples.management.ManagementDemoTelemetryHealthIT.Cluster;
import com.approok.examples.support.ExampleSupport;
import com.approok.web.HttpUtil;
import com.approok.web.app.RestAPIApplication;
import com.approok.web.config.HttpServerConfig;

import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;

class ManagementDemoMaintenanceImpactIT {
    private static final List<String> ROLES = List.of(
            "discovery", "eventbus", "auth", "orders", "inventory", "gateway", "gateway2", "management");
    private static final String ENDPOINT = "nodes/maintenance-impact";
    private static final String SHARED_ROUTE = "/orders/status";
    private static final String SINGLE_ROUTE = "/orders/dispatch";

    @Test
    void previewsLiveResourcesAndLeavesGatewayAndConsumerServing(@TempDir Path run) throws Exception {
        var telemetry = new JsonObject().put("schemaVersion", 1);
        try (var cluster = new Cluster(run, Map.of(), telemetry, Map.of(), ROLES);
                var api = cluster.setup(cluster.firstRun);
                var probe = new DemoProbe(cluster.base, cluster.firstRun)) {
            var eventbus = await("EventBus member", () -> nodeId(api, "eventbus"));
            var orders = await("orders member", () -> nodeId(api, "orders"));
            assertEquals(401, api.fetch(path(eventbus), false).statusCode());
            assertEquals(400, api.fetch(ENDPOINT, true).statusCode());
            assertEquals(404, api.fetch(path(UUID.randomUUID().toString()), true).statusCode());
            await("the demo route and remote consumer are serving", () -> trafficReady(probe));

            var workloads = await("live EventBus, queue and cache observations", () -> {
                var impact = preview(api, eventbus);
                var queue = entry(impact, "queues", "name", DemoQueues.INBOX);
                var worker = entry(impact, "queues", "name", DemoQueues.WORKER);
                return consumerNodes(impact) != null
                        && queue != null && queue.getLong("waiting") != null
                        && worker != null && worker.getLong("running") != null
                        && entry(impact, "caches", "name", DemoQueues.BACKING_CACHE) != null ? impact : null;
            });
            assertEquals(eventbus, workloads.getString("nodeId"));
            assertEquals(List.of(), consumerNodes(workloads));
            await("the original route and remote consumer still serve after preview", () -> trafficReady(probe));

            var routing = await("both gateways see the last orders targets", () -> routeImpact(api, orders, List.of()));
            assertEquals(orders, routing.getString("nodeId"));
            withAlternateNode(cluster.base, app -> {
                String alternate = await("alternate runtime member", () -> nodeId(api, "impact-alternate"));
                assertNotEquals(eventbus, alternate);
                var refreshed = await("two alternate bindings count as one node", () -> {
                    var impact = preview(api, eventbus);
                    var row = clusterConsumer(impact);
                    if (row == null || !List.of(alternate).equals(consumerNodes(impact))) return null;
                    var node = entry(row, "alternativeNodes", "nodeId", alternate);
                    return node != null && node.getInteger("registrationCount", 0) == 2 ? impact : null;
                });
                assertTrue(refreshed.getLong("queriedAt") >= workloads.getLong("queriedAt"));
                await("only the shared HTTP route gains a ready target", () -> routeImpact(api, orders, List.of(alternate)));

                app.eventBus().removeConsumer(ConsumerDiagnostics.topic(app.id()));
                var incomplete = await("a member that cannot answer diagnostics is reported", () -> {
                    var impact = preview(api, eventbus);
                    boolean sourceReported = impact.getJsonArray("issues").streamAsJsonObject().anyMatch(issue ->
                            alternate.equals(issue.getString("nodeId")) && "consumers".equals(issue.getString("section"))
                                    && !issue.getString("reason", "").isBlank());
                    var consumer = clusterConsumer(impact);
                    return impact.getBoolean("partial", false) && sourceReported && consumer != null
                            && "partial".equals(consumer.getString("status")) ? impact : null;
                });
                assertTrue(incomplete.getLong("queriedAt") >= refreshed.getLong("queriedAt"));
            });

            await("route preview refreshes after the alternate leaves", () -> routeImpact(api, orders, List.of()));
            await("the departed consumer is no longer a confirmed alternate", () -> {
                var impact = preview(api, eventbus);
                return List.of().equals(consumerNodes(impact)) ? impact : null;
            });
            probe.verifyGatewayService("orders");
        }
    }

    private static String path(String nodeId) {
        return ENDPOINT + "?nodeId=" + URLEncoder.encode(nodeId, StandardCharsets.UTF_8);
    }

    private static Boolean trafficReady(DemoProbe probe) throws Exception {
        try {
            probe.verifyGatewayService("orders");
            probe.verifyEventBus();
            return true;
        } catch (IOException unavailable) {
            if (!unavailable.getMessage().contains("returned 503")) throw unavailable;
            return null;
        }
    }

    private static JsonObject preview(Api api, String nodeId) throws Exception {
        var reply = api.fetch(path(nodeId), true);
        assertEquals(200, reply.statusCode(), "Maintenance preview HTTP status");
        assertEquals("no-store", reply.headers().firstValue("Cache-Control").orElse(""));
        var result = new JsonObject(reply.body());
        assertTrue(result.getLong("queriedAt", 0L) > 0);
        return result;
    }

    private static String nodeId(Api api, String name) throws Exception {
        var reply = api.fetch("nodes/list", true);
        assertEquals(200, reply.statusCode());
        return new JsonObject(reply.body()).getJsonArray("nodes").streamAsJsonObject()
                .filter(node -> name.equals(node.getString("name")))
                .map(node -> node.getString("nodeId"))
                .findFirst().orElse(null);
    }

    private static List<String> consumerNodes(JsonObject impact) {
        var consumer = clusterConsumer(impact);
        return consumer == null ? null : ids(consumer, "clusterReachableAlternativeNodeIds");
    }

    private static JsonObject clusterConsumer(JsonObject impact) {
        var entries = impact.getJsonArray("consumers");
        return entries == null ? null : entries.streamAsJsonObject().filter(row ->
                DemoNode.EVENT_TOPIC.equals(row.getString("topic")) && "cluster".equals(row.getString("scope")))
                .findFirst().orElse(null);
    }

    private static JsonObject routeImpact(Api api, String orders, List<String> expectedShared) throws Exception {
        var impact = preview(api, orders);
        for (String name : List.of("gateway", "gateway2")) {
            var gateway = entry(impact, "gatewayRoutes", "gatewayName", name);
            if (gateway == null || gateway.getLong("observedAt", 0L) <= 0
                    || !expectedShared.equals(getTargets(gateway, SHARED_ROUTE))
                    || !List.of().equals(getTargets(gateway, SINGLE_ROUTE))) return null;
        }
        return impact;
    }

    private static List<String> getTargets(JsonObject gateway, String path) {
        var routes = gateway.getJsonArray("routes");
        return routes == null ? null : routes.streamAsJsonObject()
                .filter(route -> "GET".equals(route.getString("method")) && path.equals(route.getString("path")))
                .findFirst().map(route -> ids(route, "remainingReadyNodeIds")).orElse(null);
    }

    private static List<String> ids(JsonObject object, String field) {
        var values = object.getJsonArray(field);
        return values == null ? null : values.getList(String.class);
    }

    private static JsonObject entry(JsonObject object, String array, String key, String value) {
        var entries = object.getJsonArray(array);
        return entries == null ? null : entries.streamAsJsonObject()
                .filter(item -> value.equals(item.getString(key))).findFirst().orElse(null);
    }

    private static void withAlternateNode(int base, CheckedAction refresh) throws Exception {
        int ports = ManagementDemoSetupIT.findPortRange();
        var communication = new CommunicationSpiConfig(SocketAddress.inetSocketAddress(ports, "127.0.0.1"));
        communication.getServerConfig().setWorkerThreads(2);
        var discovery = new DiscoveryConfig().setDiscoveryType(DiscoveryType.HTTP)
                .setDiscoveryServerAddress("http://127.0.0.1:" + base + "/dsc/");
        var app = new RestAPIApplication("impact-alternate", ExampleSupport.appRookConfig()) {
            @Override protected void configureRoutes() throws IOException {
                super.configureRoutes();
                getRouter().route(HttpMethod.GET, "/status").handler(context ->
                        HttpUtil.endResponse(context.response(), HttpResponseStatus.OK, new JsonObject().put("service", "orders")));
            }
        };
        var endpoint = new HttpServerConfig().setHost("127.0.0.1").setPort(ports + 1).setRootPath("/orders");
        endpoint.setWorkerThreads(2);
        app.setEndPointConfig(endpoint);
        app.setClusterConfig(new ClusterConfig("approok-management-demo").setCommunicationSpiConfig(communication)
                .setDiscoverySpiConfig(discovery));
        try {
            ExampleSupport.deploy(app);
            app.eventBus().consumer(DemoNode.EVENT_TOPIC, message -> message.replySuccess(new JsonObject()));
            app.eventBus().consumer(DemoNode.EVENT_TOPIC, message -> message.replySuccess(new JsonObject()));
            refresh.run(app);
        } finally {
            try {
                if (app.cluster() != null) ExampleSupport.<Void>await(app::stopApplication);
            } finally {
                ExampleSupport.shutdown(app);
            }
        }
    }

    @FunctionalInterface
    private interface CheckedAction {
        void run(RestAPIApplication app) throws Exception;
    }

    private static <T> T await(String description, Callable<T> check) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(24).toNanos();
        do {
            T result = check.call();
            if (result != null) return result;
            Thread.sleep(Duration.ofMillis(250));
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Timed out waiting for " + description);
    }
}
