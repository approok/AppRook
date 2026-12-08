package com.approok.web.app;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import com.approok.core.app.AppRookApplication;
import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.*;
import com.approok.core.documentation.ChannelDocument;
import com.approok.core.json.JsonObject;
import com.approok.core.message.*;
import com.approok.core.socket.spi.*;
import com.approok.core.type.*;
import com.approok.web.*;
import com.approok.web.config.GatewayConfig;
import com.approok.web.http.*;
import com.approok.web.http.route.*;
import io.netty.channel.ChannelFuture;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import org.junit.jupiter.api.Test;
import static com.approok.web.app.RoutingTestSupport.*;
import static com.approok.web.http.ProxyTestSupport.await;
import static org.junit.jupiter.api.Assertions.*;

/** Exercises the actual system dispatcher with JSON round trips and controlled packet/ACK loss. */
class GatewayRouteDiscoveryTest {
    @Test void publishesADocumentedRouteOverTheCatalogAndServesItThroughTheGateway() throws Exception {
        try (Network n = new Network(); var client = java.net.http.HttpClient.newHttpClient()) {
            listen(n.rest);
            var settings = GatewayConfig.getDefault();
            assertFalse(settings.isOpenApiEnabled());
            assertFalse(settings.isSwaggerUiEnabled());
            settings.setOpenApiEnabled(true);
            settings.setSwaggerUiEnabled(true);
            n.gateway.setGatewayConfig(settings);
            listen(n.gateway);
            n.current();
            int port = n.gateway.httpServerDiagnostics().sample(n.gateway.id(), null)
                    .listeners().getFirst().boundAddress().port();

            var doc = ChannelDocument.builder("Get stock")
                    .input(input -> input.parameter(ChannelDocument.FieldLocation.QUERY, "sku", String.class, true, "SKU"))
                    .response("200", "Known product", output -> output.payload(
                            "application/json", Stock.class, true, "{\"adet\":0}"))
                    .response("400", "Missing SKU")
                    .response("404", "Unknown product")
                    .build();
            n.rest.getRouter().route("stock", "/stock", HttpMethod.GET).document(doc, true).handler(context -> {
                String sku = context.request().getParam("sku");
                if (sku == null || sku.isBlank()) HttpUtil.endResponse(context.response(), HttpResponseStatus.BAD_REQUEST);
                else if (!Set.of("zero", "full").contains(sku)) HttpUtil.endResponse(context.response(), HttpResponseStatus.NOT_FOUND);
                else HttpUtil.endResponse(context.response(), HttpResponseStatus.OK,
                        new JsonObject().put("adet", sku.equals("zero") ? 0 : 5));
            });
            n.current();

            var spec = get(client, port, "/openapi.json");
            assertEquals(200, spec.statusCode());
            var json = new JsonObject(spec.body());
            assertEquals("3.1.2", json.getString("openapi"));
            var responses = json.getJsonObject("paths").getJsonObject("/api/shop/stock").getJsonObject("get")
                    .getJsonObject("responses");
            assertEquals(Set.of("200", "400", "404"), responses.toMap().keySet());
            assertEquals(0, new JsonObject(get(client, port, "/api/shop/stock?sku=zero").body()).getInteger("adet"));
            assertEquals(5, new JsonObject(get(client, port, "/api/shop/stock?sku=full").body()).getInteger("adet"));
            assertEquals(400, get(client, port, "/api/shop/stock").statusCode());
            assertEquals(400, get(client, port, "/api/shop/stock?sku=%20").statusCode());
            assertEquals(404, get(client, port, "/api/shop/stock?sku=missing").statusCode());
            assertTrue(get(client, port, "/swagger-ui/").body().contains("AppRook Gateway API"));
            assertTrue(get(client, port, "/swagger-ui/initialize.js").body().contains("supportedSubmitMethods: []"));
            assertEquals(200, get(client, port, "/swagger-ui/swagger-ui-bundle.js").statusCode());
            assertEquals(200, get(client, port, "/swagger-ui/swagger-ui.css").statusCode());

            n.rest.getRouter().removeRoute("stock");
            n.current();
            assertTrue(new JsonObject(get(client, port, "/openapi.json").body()).getJsonObject("paths").toMap().isEmpty());
        }
    }

    private static java.net.http.HttpResponse<String> get(java.net.http.HttpClient client, int port, String path)
            throws Exception {
        var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:" + port + path))
                .timeout(java.time.Duration.ofSeconds(5)).GET().build();
        return client.send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
    }

    private record Stock(int adet) {}

    static class Rest extends RestAPIApplication { Rest() { super("rest", config()); } }
    static class Gateway extends GatewayApplication { Gateway() { super("gateway", config()); } }
    static class Transport extends CommunicationSpi {
        final AppRookApplication source;
        final Map<String, AppRookApplication> peers;
        final AtomicInteger queries = new AtomicInteger(), updates = new AtomicInteger(), sends = new AtomicInteger();
        final Queue<Runnable> delayed = new ConcurrentLinkedQueue<>();
        final AtomicInteger dropMessages = new AtomicInteger(), dropAcks = new AtomicInteger();
        volatile boolean delay;
        Transport(AppRookApplication app, Cluster cluster, Map<String, AppRookApplication> peers) {
            super(app, cluster, new CommunicationSpiConfig()); this.source = app; this.peers = peers;
        }
        @Override public ChannelFuture send(ClusterNode node, AbstractInteractMessage message, int timeout,
                Handler<AbstractInteractMessage> handler) {
            sends.incrementAndGet();
            if (message.getCode() == TcpMessageCode.TCP_HTTP_ROUTES_SUBSCRIBE) queries.incrementAndGet();
            if (message.getCode() == TcpMessageCode.TCP_HTTP_ROUTES_UPDATE) updates.incrementAndGet();
            if (dropMessages.getAndUpdate(n -> Math.max(0, n - 1)) > 0) return null;
            var connection = node.getComSocket();
            TCPMessage copy = new TCPMessage() {
                @Override public ChannelFuture reply(AsyncMessageStatus status, Buffer payload, Throwable cause, boolean terminate) {
                    if (handler != null && dropAcks.getAndUpdate(n -> Math.max(0, n - 1)) == 0) {
                        AbstractInteractMessage wire = new TCPMessage().setNodeId(node.id()).setCode(TcpMessageCode.TCP_HTTP_ROUTES_ACK)
                                .setPayload(new JsonObject(payload.toString()).toBuffer()).setSocket(connection).setStatus(status);
                        Runnable deliver = () -> handler.handle(wire);
                        if (delay) delayed.add(deliver); else deliver.run();
                    }
                    return null;
                }
            };
            copy.setNodeId(source.id()).setSocket(source.getComSocket()).setCode(message.getCode())
                    .setPayload(new JsonObject(message.getPayload().toString()).toBuffer());
            peers.get(node.id()).cluster().getCommunicationSpi().getMessageReceiveHandler().handle(copy);
            return null;
        }
    }
    static class Network implements AutoCloseable {
        final RoutingTestSupport fixture = new RoutingTestSupport();
        final Rest rest = fixture.prepare(new Rest(), "/shop");
        final Gateway gateway = fixture.prepare(new Gateway(), "/api");
        final Map<String, ClusterNode> nodes = new ConcurrentHashMap<>();
        final Map<String, AppRookApplication> peers = new ConcurrentHashMap<>(Map.of(rest.id(), rest, gateway.id(), gateway));
        final Transport transport, publisherTransport;
        final GatewayRouteDiscovery discovery;
        Network() {
            rest.setComSocket(fixture.connection()); gateway.setComSocket(fixture.connection());
            nodes.put(rest.id(), rest); nodes.put(gateway.id(), gateway);
            for (AppRookApplication app : peers.values()) {
                Cluster cluster = new Cluster(); cluster.setNodes(nodes); cluster.setContext(app);
                app.cluster(cluster); cluster.setCommunicationSpi(new Transport(app, cluster, peers));
            }
            transport = (Transport) gateway.cluster().getCommunicationSpi();
            publisherTransport = (Transport) rest.cluster().getCommunicationSpi();
            discovery = new GatewayRouteDiscovery(gateway, gateway.getRouteTable());
        }
        void event(TopologyChangeEventType type, ClusterNode node) {
            // REST observes a replacement before the gateway subscribes over that replacement.
            rest.cluster().getTopologyChangeHandler().topologyChanged(type, node);
            gateway.cluster().getTopologyChangeHandler().topologyChanged(type, node);
        }
        List<GatewayRouteTable.Candidate> candidates(String path) { return gateway.getRouteTable().candidates("GET", path, Set.of()); }
        boolean available(String path) { try { return !candidates(path).isEmpty(); } catch (HttpProxyRoutingException absent) { return false; } }
        int status(String path) { try { candidates(path); return 200; } catch (HttpProxyRoutingException absent) { return absent.status().code(); } }
        void current() throws Exception { await(() -> !rest.hasPendingRouteChange()
                && Objects.equals(rest.getRouteCatalog(), gateway.getRouteTable().catalog(rest))); }
        public void close() throws Exception { discovery.close(); fixture.close(); }
    }
    @Service(rootPath = "/catalog")
    public static class Controller extends AbstractController {
        final AtomicInteger deployments = new AtomicInteger();
        @ServiceMethod(path = "items") public void items(HttpRoutingContext context) {}
        @Override public void deployed() { deployments.incrementAndGet(); }
    }

    @Test void lateGatewayReceivesRouteChangesWithoutEventBusOrPeriodicPolling() throws Exception {
        try (Network n = new Network()) {
            Controller controller = new Controller(); n.rest.setControllers(List.of(controller)); listen(n.rest);
            assertEquals(1, controller.deployments.get()); assertTrue(n.rest.getRouteCatalog().ready());
            // No EventBus at all: system catalogs do not depend on business ACL or consumers.
            assertNull(n.rest.eventBus()); assertNull(n.gateway.eventBus());
            n.discovery.start(); n.current(); assertTrue(n.available("/shop/catalog/items"));
            n.rest.getRouter().route("dynamic", "/new", HttpMethod.GET).handler(ctx -> {});
            n.current(); assertTrue(n.available("/shop/new"));
            int queries = n.transport.queries.get(), updates = n.publisherTransport.updates.get();
            for (int i = 0; i < 100; i++) n.candidates("/shop/new");
            Thread.sleep(10_500); // Crosses both the former polling interval and the former catalog lease.
            assertEquals(queries, n.transport.queries.get()); assertEquals(updates, n.publisherTransport.updates.get());
            n.rest.getRouter().removeRoute("dynamic"); n.current(); assertEquals(404, n.status("/shop/new"));
            n.rest.beforeHttpServerStop(); n.current(); assertEquals(503, n.status("/shop/catalog/items"));
        }
    }
    @Test void lostSubscriptionAndLostUpdateRecoverWithoutPolling() throws Exception {
        try (Network n = new Network()) {
            listen(n.rest); n.transport.dropMessages.set(1); n.discovery.start(); n.current();
            assertEquals(2, n.transport.queries.get());
            n.publisherTransport.dropMessages.set(1);
            n.rest.getRouter().route("latest", "/latest", HttpMethod.GET).handler(ctx -> {});
            n.current(); assertTrue(n.available("/shop/latest")); assertTrue(n.publisherTransport.updates.get() >= 2);
            int queries = n.transport.queries.get(); Thread.sleep(350); assertEquals(queries, n.transport.queries.get());
        }
    }
    @Test void lostAckRetriesIdempotentlyAndBurstPublishesOnlyLatestCatalog() throws Exception {
        try (Network n = new Network()) {
            listen(n.rest); n.discovery.start(); n.current(); n.publisherTransport.dropAcks.set(1);
            n.rest.getRouter().route("first", "/first", HttpMethod.GET).handler(ctx -> {}); n.current();
            await(() -> n.publisherTransport.updates.get() >= 2);
            n.publisherTransport.delay = true;
            n.rest.getRouter().route("burst", "/v0", HttpMethod.GET).handler(ctx -> {});
            await(() -> n.publisherTransport.delayed.size() == 1);
            int before = n.publisherTransport.updates.get();
            for (int i = 1; i <= 100; i++) n.rest.getRouter().route("burst", "/v" + i, HttpMethod.GET).handler(ctx -> {});
            Thread.sleep(75); assertEquals(before, n.publisherTransport.updates.get(), "one in-flight update per peer");
            n.publisherTransport.delay = false; n.publisherTransport.delayed.remove().run(); n.current();
            assertEquals(before + 1, n.publisherTransport.updates.get()); assertTrue(n.available("/shop/v100"));
            assertEquals(404, n.status("/shop/v0"));
        }
    }
    @Test void staleResponsesReconnectAndMembershipEventsConverge() throws Exception {
        try (Network n = new Network()) {
            listen(n.rest); n.rest.getRouter().route("old", "/old", HttpMethod.GET).handler(ctx -> {});
            n.transport.delay = true; n.discovery.start(); await(() -> n.transport.delayed.size() == 1);
            n.rest.getRouter().removeRoute("old"); n.rest.getRouter().route("new", "/new", HttpMethod.GET).handler(ctx -> {});
            n.current(); // Push can overtake the older snapshot.
            n.transport.delayed.remove().run(); assertEquals(404, n.status("/shop/old"));
            n.rest.setComSocket(n.fixture.connection()); n.event(TopologyChangeEventType.NODE_RECONNECTED, n.rest);
            await(() -> n.transport.delayed.size() == 1); Runnable stale = n.transport.delayed.remove();
            n.rest.setComSocket(n.fixture.connection()); n.event(TopologyChangeEventType.NODE_RECONNECTED, n.rest);
            stale.run(); assertEquals(503, n.status("/shop/new"));
            await(() -> n.transport.delayed.size() == 1); n.transport.delay = false; n.transport.delayed.remove().run(); n.current();
            n.nodes.remove(n.rest.id()); n.event(TopologyChangeEventType.NODE_LEFT, n.rest); assertEquals(404, n.status("/shop/new"));
            n.nodes.put(n.rest.id(), n.rest); n.event(TopologyChangeEventType.NODE_JOINED, n.rest); n.current(); assertTrue(n.available("/shop/new"));
        }
    }
    @Test void reconnectPreservesHttpBreakerAndDeparturePrunesIt() throws Exception {
        try (Network n = new Network()) {
            listen(n.rest);
            var config = com.approok.web.config.GatewayConfig.getDefault();
            config.setProxyClientConfig(new com.approok.web.config.HttpClientConfig().setEndpointFailureThreshold(1).setEndpointRecoveryDelay(60_000));
            n.gateway.setGatewayConfig(config); listen(n.gateway); n.current();
            var pool = n.gateway.webServer().getProxyClient();
            var health = pool.health();
            var endpoint = n.rest.getRouteCatalog().endpoint();
            var assignment = pool.beginAssignment(endpoint, n.gateway.getRouteTable()::containsEndpoint);
            var socket = com.approok.web.http.ProxyTestSupport.result(pool.acquire(endpoint));
            assignment.close();
            pool.release(endpoint, socket);
            com.approok.web.http.ProxyTestSupport.await(() -> pool.totalIdleSockets() == 1);
            health.tryAcquire(endpoint).failed(); assertEquals(HttpEndpointHealth.Status.OPEN, health.snapshot(endpoint).status());
            n.rest.setComSocket(n.fixture.connection()); n.event(TopologyChangeEventType.NODE_RECONNECTED, n.rest);
            assertEquals(HttpEndpointHealth.Status.OPEN, health.snapshot(endpoint).status()); n.current();
            assertEquals(HttpEndpointHealth.Status.OPEN, health.snapshot(endpoint).status());
            n.nodes.remove(n.rest.id()); n.event(TopologyChangeEventType.NODE_LEFT, n.rest);
            assertEquals(0, health.snapshot(endpoint).consecutiveFailures());
            com.approok.web.http.ProxyTestSupport.await(() -> pool.endpointSnapshots().isEmpty());
        }
    }
    @Test void directGatewayStopCancelsRetriesAndUnsubscribes() throws Exception {
        try (Network n = new Network()) {
            listen(n.rest); listen(n.gateway); n.current();
            n.publisherTransport.dropAcks.set(1); n.rest.getRouter().route("one", "/one", HttpMethod.GET).handler(ctx -> {}); n.current();
            n.gateway.webServer().stop();
            n.gateway.getContextEventLoopGroup().next().submit(() -> {}).sync();
            int sends = n.publisherTransport.sends.get(), queries = n.transport.queries.get();
            n.rest.getRouter().route("two", "/two", HttpMethod.GET).handler(ctx -> {});
            Thread.sleep(2400); assertEquals(sends, n.publisherTransport.sends.get()); assertEquals(queries, n.transport.queries.get());
            assertFalse(n.available("/shop/two"));
        }
    }
    @Test void gatewayRestartInvalidatesItsPreviousSubscriptionCatalogUntilRefetched() throws Exception {
        try (Network n = new Network()) {
            listen(n.rest); n.rest.getRouter().route("before", "/before", HttpMethod.GET).handler(ctx -> {});
            listen(n.gateway); n.current(); assertTrue(n.available("/shop/before"));
            n.gateway.webServer().stop();
            n.rest.getRouter().removeRoute("before"); n.rest.getRouter().route("after", "/after", HttpMethod.GET).handler(ctx -> {});
            n.transport.delay = true; listen(n.gateway); await(() -> !n.transport.delayed.isEmpty());
            assertEquals(503, n.status("/shop/before")); assertEquals(503, n.status("/shop/after"));
            n.transport.delay = false; n.transport.delayed.remove().run(); n.current();
            assertEquals(404, n.status("/shop/before")); assertTrue(n.available("/shop/after"));
        }
    }
    @Test void sessionAndNodeIdentityRejectForeignUpdatesWithoutDamagingCurrentCatalog() throws Exception {
        try (Network n = new Network()) {
            listen(n.rest); n.rest.getRouter().route("real", "/real", HttpMethod.GET).handler(ctx -> {});
            n.discovery.start(); n.current();
            var replies = new java.util.concurrent.atomic.AtomicReference<JsonObject>();
            var unknownSession = new TCPMessage().setCode(TcpMessageCode.TCP_HTTP_ROUTES_UPDATE)
                    .setPayload(n.rest.getRouteCatalog().toJson().put("session", "obsolete-session").toBuffer());
            n.publisherTransport.send(n.gateway, unknownSession, 2000, response -> replies.set(response.getPayload().toJsonObject()));
            assertTrue(replies.get().getBoolean("unavailable")); assertTrue(n.available("/shop/real"));
            // An authenticated REST peer still cannot subscribe as a gateway.
            n.rest.setNodeType(NodeType.RestAPIApp);
            var subscribe = new TCPMessage().setCode(TcpMessageCode.TCP_HTTP_ROUTES_SUBSCRIBE)
                    .setPayload(new JsonObject().put("session", "foreign").toBuffer());
            n.publisherTransport.send(n.rest, subscribe, 2000, response -> replies.set(response.getPayload().toJsonObject()));
            assertTrue(replies.get().getBoolean("unavailable")); n.current();
        }
    }
    @Test void applicationRouteObserverCannotReplaceCatalogUpdates() throws Exception {
        try (Network n = new Network()) {
            listen(n.rest); n.discovery.start(); n.current();
            var observed = new AtomicInteger(); n.rest.getRouter().onRoutesChanged(observed::incrementAndGet);
            var route = n.rest.getRouter().route("app", "/app", HttpMethod.GET); route.handler(ctx -> {});
            n.current(); assertTrue(n.available("/shop/app")); assertTrue(observed.get() > 0);
            long revision = n.rest.getRouteCatalog().revision();
            n.rest.getRouter().onRoutesChanged(() -> { throw new IllegalStateException("application callback"); });
            route.handler(ctx -> {});
            com.approok.web.http.ProxyTestSupport.result(route.whenApplied());
            n.current(); assertTrue(n.rest.getRouteCatalog().revision() > revision);
        }
    }
    @Test void failedListenerNeverPublishesReadyCatalog() throws Exception {
        try (RoutingTestSupport fixture = new RoutingTestSupport(); java.net.ServerSocket occupied = new java.net.ServerSocket(0)) {
            Rest rest = fixture.prepare(new Rest(), "/shop"); rest.getEndPointConfig().setPort(occupied.getLocalPort());
            assertThrows(ExecutionException.class, () -> listen(rest)); assertFalse(rest.getRouteCatalog().ready());
        }
    }
    @Test void endpointReloadReplacesRootPortAndPrunesOldEndpointHealth() throws Exception {
        try (Network n = new Network()) {
            n.rest.setControllers(List.of(new Controller())); listen(n.rest); listen(n.gateway); n.current();
            HttpServer previous = n.rest.webServer(); var oldEndpoint = n.rest.getRouteCatalog().endpoint();
            var health = n.gateway.webServer().getProxyClient().health(); health.tryAcquire(oldEndpoint).failed();
            var next = new com.approok.web.config.HttpServerConfig();
            next.setHost("127.0.0.1"); next.setPort(0); next.setWorkerThreads(1); next.setRootPath("/v2/shop");
            n.rest.beforeHttpServerStop(); previous.stop(); n.rest.setEndPointConfig(next); listen(n.rest); n.current();
            assertEquals(next.getPort(), n.candidates("/v2/shop/catalog/items").getFirst().endpoint().getPort());
            assertEquals(404, n.status("/shop/catalog/items")); assertEquals(0, health.snapshot(oldEndpoint).consecutiveFailures());
            assertTrue(previous.getWorkerGroup().terminationFuture().await(4, TimeUnit.SECONDS)); assertTrue(n.rest.getRouteCatalog().ready());
            n.rest.webServer().stop(); await(() -> !n.rest.getRouteCatalog().ready()); n.current();
            assertEquals(503, n.status("/v2/shop/catalog/items"));
        }
    }
}
