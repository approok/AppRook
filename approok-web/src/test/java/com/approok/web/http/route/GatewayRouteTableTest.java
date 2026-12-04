package com.approok.web.http.route;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.documentation.ChannelDocument;
import com.approok.core.json.JsonObject;
import com.approok.web.app.RoutingTestSupport;
import com.approok.web.http.HttpProxyRoutingException;
import com.approok.web.http.HttpEndpointHealth.Admission;
import org.junit.jupiter.api.Test;
import static com.approok.web.app.RoutingTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

class GatewayRouteTableTest {
    @Test void maintenanceUsesWinningBucketsAndDistinctProxyReadyDestinations() throws Exception {
        try (var fixture = new RoutingTestSupport()) {
            Map<String, ClusterNode> nodes = new HashMap<>();
            var selected = fixture.node("selected", "/shop", 9001);
            var alias = fixture.node("alias", "/shop", 9001);
            var ready = fixture.node("ready", "/shop", 9002);
            var recovery = fixture.node("recovery", "/shop", 9003);
            var blocked = fixture.node("blocked", "/shop", 9004);
            var disconnected = fixture.node("stale", "/shop", 9005);
            var wildcard = new HttpRouteDescriptor(null, "/shop", true);
            var exact = route("GET", "/shop/detail");
            var table = new GatewayRouteTable(() -> nodes);
            for (var node : List.of(selected, alias, ready, recovery, blocked, disconnected)) {
                nodes.put(node.id(), node);
                var routes = node == ready ? new HttpRouteDescriptor[]{route("GET", "/shop"), exact}
                        : node == selected ? new HttpRouteDescriptor[]{wildcard, exact} : new HttpRouteDescriptor[]{wildcard};
                assertTrue(table.update(node, node.getComSocket(), fixture.catalog(node, 1, true, routes)));
            }
            disconnected.setComSocket(fixture.connection());
            var view = table.maintenanceObservation("gateway", selected.id(), false, true, true, endpoint -> switch (endpoint.getPort()) {
                case 9003 -> Admission.PROBE_ELIGIBLE;
                case 9004 -> Admission.BLOCKED;
                default -> Admission.READY;
            });
            assertEquals("partial", view.status());
            assertTrue(view.reasons().contains("catalogs_incomplete"));
            var rootGet = view.routes().stream().filter(row -> "/shop".equals(row.path()) && "GET".equals(row.method()))
                    .findFirst().orElseThrow();
            assertEquals("exact", rootGet.match());
            assertEquals("ready", rootGet.selectedState());
            assertEquals(List.of("ready"), rootGet.remainingReadyNodeIds());
            assertEquals(List.of("recovery"), rootGet.probeEligibleNodeIds());
            var rootOther = view.routes().stream().filter(row -> "/shop".equals(row.path()) && "exact".equals(row.match()) && row.method() == null)
                    .findFirst().orElseThrow();
            assertEquals(List.of("GET"), rootOther.excludedMethods());
            assertEquals(List.of(), rootOther.remainingReadyNodeIds());
            var descendants = view.routes().stream().filter(row -> "/shop".equals(row.path()) && "prefix".equals(row.match()))
                    .findFirst().orElseThrow();
            assertNull(descendants.method());
            assertEquals(List.of(), descendants.remainingReadyNodeIds());
            assertEquals(List.of("recovery"), descendants.probeEligibleNodeIds());
            var detail = view.routes().stream().filter(row -> "/shop/detail".equals(row.path())).findFirst().orElseThrow();
            assertEquals(List.of("ready"), detail.remainingReadyNodeIds());
            assertEquals(List.of(), detail.probeEligibleNodeIds());
            var ingress = table.maintenanceObservation("gateway", "gateway", true, true, false, endpoint -> fail("Unbound gateway"));
            assertTrue(ingress.reasons().contains("gateway_not_listening"));
            assertTrue(ingress.routes().stream().allMatch(row -> "ingress".equals(row.selectedRole())
                    && "not_listening".equals(row.selectedState()) && row.remainingReadyNodeIds().isEmpty()));
        }
    }

    @Test void documentsOnlyOperationsCoveredByCompatibleReplicaCatalogs() throws Exception {
        try (RoutingTestSupport fixture = new RoutingTestSupport()) {
            ClusterNode a = fixture.node("a", "/shop", 9001), b = fixture.node("b", "/shop", 9002);
            GatewayRouteTable table = new GatewayRouteTable(() -> Map.of(a.id(), a, b.id(), b));
            HttpRouteDescriptor orders = route("GET", "/shop/orders");
            var operation = HttpOpenApi.operation(ChannelDocument.builder("Orders").response("200", "OK").build());
            var advertised = new HttpRouteAdvertisement(fixture.catalog(a, 1, true, orders),
                    Map.of(orders, operation.encode()));
            var wire = new JsonObject(advertised.toJson().encode());
            assertEquals(advertised.catalog(), HttpRouteCatalog.fromJson(wire));
            assertEquals(advertised.operations(), HttpRouteAdvertisement.fromJson(wire).operations());
            assertTrue(HttpRouteAdvertisement.fromJson(wire.put("openApi", new JsonObject().put("version", 42)))
                    .operations().isEmpty());
            assertTrue(table.updateAdvertisement(a, a.getComSocket(), advertised));

            assertTrue(table.update(b, b.getComSocket(), fixture.catalog(b, 1, true, orders)));
            assertTrue(table.openApiDocument("/api").getJsonObject("paths").toMap().isEmpty());
            var divergent = HttpOpenApi.operation(ChannelDocument.builder("Orders").response("204", "Empty").build());
            assertTrue(table.updateAdvertisement(b, b.getComSocket(), new HttpRouteAdvertisement(
                    fixture.catalog(b, 2, true, orders), Map.of(orders, divergent.encode()))));
            assertTrue(table.openApiDocument("/api").getJsonObject("paths").toMap().isEmpty());
            assertEquals(2, table.candidates("GET", "/shop/orders", Set.of()).size());

            assertTrue(table.updateAdvertisement(b, b.getComSocket(), new HttpRouteAdvertisement(
                    fixture.catalog(b, 3, true, orders), Map.of(orders, operation.encode()))));
            assertEquals(Set.of("/api/shop/orders"), table.openApiDocument("/api").getJsonObject("paths").toMap().keySet());
        }
    }

    @Test void snapshotsAreVersionedAndRoundTripWithoutLosingMethodsOrPrefixes() throws Exception {
        try (RoutingTestSupport fixture = new RoutingTestSupport()) {
            ClusterNode node = fixture.node("a", "/shop", 9001);
            HttpRouteCatalog catalog = fixture.catalog(node, 3, true, route("GET", "/shop/orders"),
                    route(null, "/shop/any"), new HttpRouteDescriptor("GET", "/shop/assets", true));
            assertEquals(catalog, HttpRouteCatalog.fromJson(new JsonObject(catalog.toJson().encode())));
            assertThrows(IllegalArgumentException.class, () -> HttpRouteCatalog.fromJson(catalog.toJson().put("version", 99)));
        }
    }

    @Test void revisionConnectionAndMembershipGuardsRejectStaleUpdates() throws Exception {
        try (RoutingTestSupport fixture = new RoutingTestSupport()) {
            Map<String, ClusterNode> nodes = new ConcurrentHashMap<>();
            GatewayRouteTable table = new GatewayRouteTable(() -> nodes);
            ClusterNode node = fixture.node("a", "/shop", 9001); nodes.put("a", node);
            Object firstConnection = node.getComSocket();
            assertTrue(table.update(node, firstConnection, fixture.catalog(node, 2, true, route("GET", "/shop/new"))));
            assertFalse(table.update(node, firstConnection, fixture.catalog(node, 1, true, route("GET", "/shop/old"))));
            assertEquals(1, table.candidates("GET", "/shop/new", Set.of()).size());
            assertEquals(404, error(table, "/shop/old"));
            node.setComSocket(fixture.connection());
            assertEquals(503, error(table, "/shop/new"));
            table.reconcile();
            assertFalse(table.update(node, firstConnection, fixture.catalog(node, 3, true, route("GET", "/shop/old"))));
            assertTrue(table.update(node, node.getComSocket(), fixture.catalog(node, 4, true, route("GET", "/shop/new"))));
            nodes.remove("a");
            assertEquals(503, error(table, "/shop/new")); // rejected even before the next reconciliation tick
            table.reconcile(); assertEquals(404, error(table, "/shop/new"));
            ClusterNode replacement = fixture.node("a", "/shop", 9002); nodes.put("a", replacement);
            assertFalse(table.update(node, node.getComSocket(), fixture.catalog(node, 99, true, route("GET", "/shop/old"))));
            assertTrue(table.update(replacement, replacement.getComSocket(), fixture.catalog(replacement, 1, true, route("GET", "/shop/new"))));
            assertEquals(9002, table.candidates("GET", "/shop/new", Set.of()).getFirst().endpoint().getPort());
        }
    }

    @Test void catalogValidityTracksConnectionAndReadinessWithoutAPollingLease() throws Exception {
        try (RoutingTestSupport fixture = new RoutingTestSupport()) {
            Map<String, ClusterNode> nodes = new ConcurrentHashMap<>();
            GatewayRouteTable table = new GatewayRouteTable(() -> nodes);
            ClusterNode node = fixture.node("legacy", "/shop", 9001); nodes.put(node.id(), node); table.reconcile();
            assertEquals(503, error(table, "/shop/anything"));
            assertEquals(404, error(table, "/shopx/anything"));
            table.update(node, node.getComSocket(), fixture.catalog(node, 1, false, route("GET", "/shop/orders")));
            assertEquals(503, error(table, "/shop/orders"));
            HttpRouteCatalog ready = fixture.catalog(node, 2, true, route("GET", "/shop/orders"));
            table.update(node, node.getComSocket(), ready);
            assertEquals(1, table.candidates("GET", "/shop/orders", Set.of()).size());
            ((RoutingTestSupport.ActiveSocket) node.getComSocket()).active = false;
            assertEquals(503, error(table, "/shop/orders"));
            assertEquals(503, error(table, "/shop/unknown"));
            assertEquals(503, assertThrows(HttpProxyRoutingException.class,
                    () -> table.candidates("POST", "/shop/orders", Set.of())).status().code());
            ((RoutingTestSupport.ActiveSocket) node.getComSocket()).active = true;
            assertEquals(1, table.candidates("GET", "/shop/orders", Set.of()).size());
        }
    }

    @Test void concurrentReplacementNeverExposesAnUnrelatedNodeOrPartialSnapshot() throws Exception {
        try (RoutingTestSupport fixture = new RoutingTestSupport()) {
            Map<String, ClusterNode> nodes = new ConcurrentHashMap<>(); GatewayRouteTable table = new GatewayRouteTable(() -> nodes);
            ClusterNode a = fixture.node("a", "/shop", 9001), b = fixture.node("b", "/shop", 9002);
            nodes.put("a", a); nodes.put("b", b);
            table.update(a, a.getComSocket(), fixture.catalog(a, 1, false, route("GET", "/shop/orders")));
            table.update(b, b.getComSocket(), fixture.catalog(b, 1, true, route("GET", "/shop/payments")));
            try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
                Future<?> writer = executor.submit(() -> {
                    for (int i = 2; i <= 501; i++) table.update(a, a.getComSocket(),
                            fixture.catalog(a, i, i % 2 == 0, route("GET", "/shop/orders")));
                });
                Future<?> reader = executor.submit(() -> {
                    for (int i = 0; i < 1000; i++) {
                        try { assertEquals(List.of(a), table.candidates("GET", "/shop/orders", Set.of()).stream().map(GatewayRouteTable.Candidate::node).toList()); }
                        catch (HttpProxyRoutingException unavailable) { assertEquals(503, unavailable.status().code()); }
                    }
                });
                writer.get(5, TimeUnit.SECONDS); reader.get(5, TimeUnit.SECONDS);
            }
        }
    }

    private int error(GatewayRouteTable table, String path) {
        return assertThrows(HttpProxyRoutingException.class, () -> table.candidates("GET", path, Set.of())).status().code();
    }

    @Test void reservationRechecksWinningPathAndSurvivesCatalogResetUntilReleased() throws Exception {
        try (RoutingTestSupport fixture = new RoutingTestSupport()) {
            Map<String, ClusterNode> nodes = new ConcurrentHashMap<>();
            GatewayRouteTable table = new GatewayRouteTable(() -> nodes);
            ClusterNode parent = fixture.node("parent", "/shop", 9001), exact = fixture.node("exact", "/shop", 9002);
            nodes.put(parent.id(), parent); nodes.put(exact.id(), exact);
            table.update(parent, parent.getComSocket(), fixture.catalog(parent, 1, true,
                    new HttpRouteDescriptor("GET", "/shop", true)));
            var selected = table.candidates("GET", "/shop/child", Set.of()).getFirst();
            Runnable reservation = table.reserve(selected, "GET", "/shop/child");
            table.update(exact, exact.getComSocket(), fixture.catalog(exact, 1, true, route("POST", "/shop/child")));
            assertThrows(HttpProxyRoutingException.class, () -> table.reserve(selected, "GET", "/shop/child"));
            table.clear();
            var drained = table.whenDrained(parent.id()); assertFalse(drained.isDone());
            assertThrows(HttpProxyRoutingException.class, () -> table.reserve(selected, "GET", "/shop/child"));
            reservation.run(); reservation.run(); assertTrue(drained.isDone());
        }
    }
}
