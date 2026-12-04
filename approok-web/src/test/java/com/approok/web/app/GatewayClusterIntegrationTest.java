package com.approok.web.app;

import java.util.*;
import org.junit.jupiter.api.Test;
import static com.approok.web.app.ClusterProcessTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

class GatewayClusterIntegrationTest {
    @Test void separateProcessesExchangeCatalogsAndRecoverAfterNodeRestart() throws Exception {
        try (ClusterProcessTestSupport cluster = new ClusterProcessTestSupport()) {
            cluster.start("discovery", "discovery");
            var orders = cluster.start("orders", "orders");
            var payments = cluster.start("payments", "payments");
            var gateway = cluster.start("gateway", "gateway");
            await(() -> gateway.candidates("GET", "/shop/common").equals(Set.of("orders", "payments"))
                    && gateway.candidates("GET", "/shop/orders").equals(Set.of("orders"))
                    && gateway.candidates("POST", "/shop/orders").equals(Set.of("payments"))
                    && gateway.candidates("GET", "/shop/payments").equals(Set.of("payments")), 25,
                    "Gateway did not receive both real catalogs. Logs: " + cluster.output);
            assertEquals("orders|GET|/shop/orders?x=1", cluster.request(gateway, "GET", "/shop/orders?x=1").body());
            assertEquals("payments|POST|/shop/orders", cluster.request(gateway, "POST", "/shop/orders").body());
            Set<String> targets = new HashSet<>();
            for (int i = 0; i < 40; i++) {
                var response = cluster.request(gateway, "GET", "/shop/common");
                assertEquals(200, response.statusCode()); targets.add(response.body().split("\\|")[0]);
            }
            assertEquals(Set.of("orders", "payments"), targets);
            var membership = gateway.stats(false);
            assertEquals(membership.getInteger("nodes"), membership.getJsonObject("cacheIdentities").size(),
                    "HTTP discovery must preserve every node's durable cache identity");
            try (ClusterTraffic traffic = new ClusterTraffic(cluster, gateway)) {
                await(() -> traffic.completed() >= 200, 10, "Load did not start");
                for (int update = 0; update < 5; update++) {
                    orders.route("add", "GET", "/dynamic");
                    await(() -> gateway.candidates("GET", "/shop/dynamic").equals(Set.of("orders")), 10, "Dynamic route not discovered");
                    assertEquals(200, cluster.request(gateway, "GET", "/shop/dynamic").statusCode());
                    orders.route("remove", "GET", "/dynamic");
                    await(() -> gateway.candidates("GET", "/shop/dynamic").isEmpty(), 10, "Removed route retained");
                    traffic.sample();
                }
                orders.close();
                await(() -> gateway.candidates("GET", "/shop/common").equals(Set.of("payments")), 15, "Dead node remained eligible");
                for (int i = 0; i < 20; i++) assertEquals("payments|GET|/shop/common", cluster.request(gateway, "GET", "/shop/common").body());
                cluster.start("orders", "orders-restarted");
                // Programmatic registration publishes successive snapshots; wait for the
                // actual route under test, not just the earlier /common registration.
                await(() -> gateway.candidates("GET", "/shop/common").equals(Set.of("orders-restarted", "payments"))
                        && gateway.candidates("GET", "/shop/orders").equals(Set.of("orders-restarted")), 25, "Restarted node not discovered");
                assertEquals("orders-restarted|GET|/shop/orders", cluster.request(gateway, "GET", "/shop/orders").body());
                for (int sample = 0; sample < 15; sample++) { traffic.sample(); Thread.sleep(1000); }
            }
            String previousConnection = gateway.stats(false).getJsonObject("clusterConnections").getString("orders-restarted");
            cluster.processes.getLast().command("disconnect");
            await(() -> {
                String connection = gateway.stats(false).getJsonObject("clusterConnections").getString("orders-restarted");
                return connection != null && !connection.equals(previousConnection)
                        && gateway.candidates("GET", "/shop/orders").equals(Set.of("orders-restarted"));
            }, 30, "Catalog did not recover after real cluster socket reconnect");
            assertEquals("orders-restarted|GET|/shop/orders", cluster.request(gateway, "GET", "/shop/orders").body());
            for (var node : cluster.processes) assertFalse(java.nio.file.Files.readString(node.log).contains("LEAK:"), "Buffer leak: " + node.log);
            System.out.println("Real cluster verification logs: " + cluster.output);
        }
    }
}
