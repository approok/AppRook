package com.approok.web.http.route;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import com.approok.core.documentation.ChannelDocument;
import com.approok.web.app.*;
import com.approok.web.http.HttpRequest;
import io.netty.handler.codec.http.HttpMethod;
import org.junit.jupiter.api.Test;
import static com.approok.web.app.RoutingTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

class HttpRouteMatchingTest {
    @Test void routeDocumentationFollowsTheRegisteredHandler() throws Exception {
        try (RoutingTestSupport fixture = new RoutingTestSupport()) {
            HttpRouter router = fixture.rest("/shop").getRouter();
            var document = ChannelDocument.builder("Read order").response("200", "Found").build();
            HttpRoute route = router.route("order", "/orders", HttpMethod.GET).document(document);
            assertTrue(router.documentedRoutes().isEmpty());

            route.handler(context -> {});
            assertEquals(document, route.document().orElseThrow());
            assertEquals(List.of(new HttpRouter.DocumentedRoute(route("GET", "/shop/orders"), document)),
                    router.documentedRoutes());

            router.removeRoute("order");
            assertTrue(router.documentedRoutes().isEmpty());
        }
    }

    @Test void exactMatchesNeverBypassMethodAndPrefixUsesSegmentBoundary() {
        HttpPath path = new HttpPath("/shop/order", "orders", HttpMethod.GET, 0, true);
        assertTrue(path.checkMatch("/shop/order", HttpMethod.GET));
        assertTrue(path.checkMatch("/shop/order/?page=1", HttpMethod.GET));
        assertFalse(path.checkMatch("/shop/order", HttpMethod.POST));
        assertFalse(path.checkMatch("/shop/orders/1", HttpMethod.GET));
        assertFalse(new HttpPath("/shop/order", "off", null, 0, false).checkMatch("/shop/order", HttpMethod.GET));
    }

    @Test void gatewayPrefixIsValidatedAndRawQueryIsPreserved() {
        assertEquals("/shop/orders?q=%2F&a=1", HttpRouteMatcher.stripGatewayPrefix("/api/shop/orders?q=%2F&a=1", "/api/"));
        assertEquals("/?q=1", HttpRouteMatcher.stripGatewayPrefix("/api?q=1", "/api"));
        assertEquals("/shop", HttpRouteMatcher.stripGatewayPrefix("/shop", ""));
        assertThrows(IllegalArgumentException.class, () -> HttpRouteMatcher.stripGatewayPrefix("/apix/shop", "/api"));
        assertThrows(IllegalArgumentException.class, () -> HttpRouteMatcher.stripGatewayPrefix("/bad/shop", "/api"));
        assertThrows(IllegalArgumentException.class, () -> HttpRouteMatcher.path("/shop#fragment"));
        assertThrows(IllegalArgumentException.class, () -> HttpRouteMatcher.path("http://example/shop"));
        assertThrows(IllegalArgumentException.class, () -> HttpRouteMatcher.path("/%2e%2e/shop"));
        assertEquals("/shop/orders", HttpRouteMatcher.path("/shop/a/../%6frders/?q=1"));
    }

    @Test void rewrittenRequestUriAndParsedViewStayConsistent() {
        HttpRequest request = request("GET", "/api/shop?old=1");
        request.setUri("/shop?new=2");
        assertEquals("/shop", request.getURI().getPath());
        assertEquals("2", request.getParam("new"));
        assertFalse(request.hasParam("old"));
    }

    @Test void middlewareDoesNotAdvertiseACatchAllAndGetPostHaveSeparateTargets() throws Exception {
        try (RoutingTestSupport fixture = new RoutingTestSupport()) {
            RestAPIApplication rest = fixture.rest("/shop");
            HttpRouter router = rest.getRouter();
            HttpRoute middleware = router.route().middleware(); middleware.handler(ctx -> ctx.next());
            HttpRoute get = router.route(HttpMethod.GET, "/orders"); get.handler(ctx -> {});
            HttpRoute post = router.route(HttpMethod.POST, "/orders"); post.handler(ctx -> {});
            assertEquals(2, router.routeDescriptors().size());
            assertEquals(List.of(middleware, get), router.getRoute(request("GET", "/shop/orders/?q=1")));
            assertEquals(List.of(middleware, post), router.getRoute(request("POST", "/shop/orders")));
            assertNull(router.getRoute(request("DELETE", "/shop/orders")));
            assertNull(router.getRoute(request("GET", "/shop/missing")));
            rest.getEndPointConfig().setOnNotFoundHandleParentPath(true);
            assertNull(router.getRoute(request("GET", "/shop/missing")), "middleware must not become a fallback endpoint");
        }
    }

    @Test void exactRouteWinsOverParentAndStaticPrefixAndAnyMethodIsExplicit() throws Exception {
        try (RoutingTestSupport fixture = new RoutingTestSupport()) {
            RestAPIApplication rest = fixture.rest("/shop"); HttpRouter router = rest.getRouter();
            rest.getEndPointConfig().setOnNotFoundHandleParentPath(true);
            router.route(HttpMethod.GET, "/orders").handler(ctx -> ctx.next());
            HttpRoute exact = router.route(HttpMethod.POST, "/orders/new"); exact.handler(ctx -> {});
            assertNull(router.getRoute(request("GET", "/shop/orders/new")));
            assertEquals(exact, router.getRoute(request("POST", "/shop/orders/new")).getLast());
            assertNotNull(router.getRoute(request("GET", "/shop/orders/123")));
            assertNull(router.getRoute(request("GET", "/shop/ordersx/123")));
            router.routeFile("static", "/assets", Path.of("assets"));
            HttpRoute health = router.route("/assets/health"); health.handler(ctx -> {});
            assertEquals(health, router.getRoute(request("PATCH", "/shop/assets/health")).getLast());
            assertTrue(router.routeDescriptors().contains(new HttpRouteDescriptor("GET", "/shop/assets", true)));
        }
    }

    @Test void manifestTracksHandlerReadinessReplacementRemovalAndDisabledRoutes() throws Exception {
        try (RoutingTestSupport fixture = new RoutingTestSupport()) {
            HttpRouter router = fixture.rest("/v1/shop/").getRouter(); AtomicInteger updates = new AtomicInteger();
            router.onRoutesChanged(updates::incrementAndGet);
            HttpRoute route = router.route("orders", "/orders", HttpMethod.GET);
            assertTrue(router.routeDescriptors().isEmpty());
            route.handler(ctx -> {});
            assertEquals(List.of(route("GET", "/v1/shop/orders")), router.routeDescriptors());
            ((HttpRouteImpl) route).setPath(new HttpPath("/v1/shop/orders", "orders", HttpMethod.GET, 1, false));
            assertTrue(router.routeDescriptors().isEmpty());
            router.route("orders", "/payments", HttpMethod.POST).handler(ctx -> {});
            assertEquals(List.of(route("POST", "/v1/shop/payments")), router.routeDescriptors());
            router.removeRoute("orders"); assertTrue(router.routeDescriptors().isEmpty());
            assertTrue(updates.get() >= 5);
        }
    }
}
