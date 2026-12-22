package com.approok.core.eventbus;

import com.approok.core.Context;
import com.approok.core.app.AppRookConfig;
import com.approok.core.cluster.Cluster;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.cluster.discovery.Discovery.MemberConnection;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.cluster.discovery.TCPDiscovery;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonDecodeException;
import com.approok.core.json.JsonObject;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.core.type.AsyncMessageStatus;
import com.approok.core.type.NodeType;
import com.approok.core.type.TcpMessageCode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

class SessionValidationTest {
    private static final String TOPIC = "example.auth.validate";
    private static final String PREFIX = "urn:approok:cluster:00000000-0000-0000-0000-000000000001:member:";
    private static final String AUTH = PREFIX + "00000000-0000-0000-0000-000000000010";
    private static final String REST_A = PREFIX + "00000000-0000-0000-0000-000000000011";
    private static final String REST_B = PREFIX + "00000000-0000-0000-0000-000000000012";
    private static final String OTHER = PREFIX + "00000000-0000-0000-0000-000000000013";

    private Context context;

    private static JsonObject settings() {
        return new JsonObject().put("topic", TOPIC).put("authMemberUri", AUTH)
                .put("restMemberUris", new JsonArray().add(REST_A).add(REST_B));
    }

    private static EventBusConfig config(JsonObject block) {
        return EventBusConfig.of(new JsonObject().put("accessEntry", new JsonArray()).put("sessionValidation", block));
    }

    @Test
    void decodesOnlyTheConfiguredMembersWithoutGrantingGeneralAccess() {
        var config = config(settings());
        var policy = config.getSessionValidation();
        assertEquals(TOPIC, policy.topic());
        assertEquals(AUTH, policy.authMemberUri());
        assertEquals(List.of(REST_A, REST_B), policy.restMemberUris());
        assertThrows(UnsupportedOperationException.class, () -> policy.restMemberUris().add(OTHER));
        assertTrue(config.getAccessEntry().isEmpty());
    }

    @Test
    void rejectsIncompleteAmbiguousAndCrossClusterIdentities() {
        String foreign = "urn:approok:cluster:00000000-0000-0000-0000-000000000002:member:"
                + "00000000-0000-0000-0000-000000000012";
        assertThrows(JsonDecodeException.class, () -> config(null));
        assertThrows(JsonDecodeException.class, () -> config(new JsonObject()));
        assertThrows(JsonDecodeException.class, () -> config(settings().put("topic", "example.auth.*")));
        assertThrows(JsonDecodeException.class, () -> config(settings().put("authMemberUri", "auth")));
        for (var rest : List.of(new JsonArray().add(REST_A), new JsonArray().add(REST_A).add(REST_A),
                new JsonArray().add(AUTH).add(REST_B), new JsonArray().add(REST_A).add(foreign),
                new JsonArray().add(REST_A).add(42), new JsonArray().add(REST_A).add(REST_B).add(OTHER))) {
            assertThrows(JsonDecodeException.class, () -> config(settings().put("restMemberUris", rest)));
        }
    }

    @Test
    void absentPolicyPreservesLocalRequestsButAnEnabledPolicyCannotFallBackToThem() throws Exception {
        context = newContext(NodeType.RestAPIApp);
        var ordinary = EventBusConfig.of(new JsonObject().put("accessEntry", new JsonArray()));
        assertNull(ordinary.getSessionValidation());
        assertTrue(localRequest(ordinary, 1).succeeded());
        var denied = localRequest(config(settings()), 0);
        assertTrue(denied.failed());
        assertInstanceOf(SecurityException.class, denied.cause());
    }

    private EventBusMessage localRequest(EventBusConfig config, int expectedDeliveries) throws Exception {
        var bus = new EventBus(context, config);
        try {
            bus.init(false);
            var calls = new AtomicInteger();
            bus.consumer(TOPIC, request -> {
                calls.incrementAndGet();
                request.replySuccess("ok");
            });
            var result = new CompletableFuture<EventBusMessage>();
            bus.request(TOPIC, "request", result::complete);
            var reply = result.get(5, SECONDS);
            assertEquals(expectedDeliveries, calls.get());
            assertTrue(bus.getQueue(TOPIC) == null || bus.getQueue(TOPIC).isEmpty());
            return reply;
        } finally {
            bus.close();
        }
    }

    @Test
    void reconfigurationCannotEnableSessionValidationOnAnUnprotectedBus() {
        context = newContext(NodeType.RestAPIApp);
        var original = new EventBusConfig();
        var bus = new EventBus(context, original);
        try {
            assertThrows(IllegalArgumentException.class, () -> original.setSessionValidation(Map.of(
                    "topic", TOPIC, "authMemberUri", AUTH, "restMemberUris", List.of(REST_A, REST_B))));
            assertThrows(IllegalArgumentException.class, () -> bus.setConfig(config(settings())));
            assertNull(bus.getConfig().getSessionValidation());
        } finally {
            bus.close();
        }
    }

    @Test
    void runningBusRejectsPolicyChangesButAllowsOrdinaryTimeoutUpdates() {
        context = newContext(NodeType.RestAPIApp);
        var bus = new EventBus(context, config(settings()));
        try {
            var updated = config(settings());
            updated.setTimeout(1234);
            bus.setConfig(updated);
            assertEquals(1234, bus.getConfig().getTimeout());
            assertThrows(IllegalArgumentException.class, () -> bus.setConfig(new EventBusConfig()));
            var differentAuth = config(settings().put("authMemberUri", OTHER));
            assertThrows(IllegalArgumentException.class, () -> bus.setConfig(differentAuth));
            assertEquals(AUTH, bus.getConfig().getSessionValidation().authMemberUri());
        } finally {
            bus.close();
        }
    }

    @Test
    void bothRestMembersCanRequestOnlyTheConfiguredAuthTopic() {
        try (var link = new Link(NodeType.RestAPIApp, NodeType.AuthApp)) {
            for (String rest : List.of(REST_A, REST_B)) {
                link.admit(rest, AUTH);
                assertNotNull(link.bind(true));
                assertNull(link.bind(false));
            }
            link.admit(OTHER, AUTH);
            assertNull(link.bind(true));
            link.admit(REST_A, OTHER);
            assertNull(link.bind(true));
            link.admit(REST_A, AUTH);
            link.request.setTopic(TOPIC + ".other");
            assertNull(link.bind(true));
            link.request.setTopic(TOPIC).oneWay(true);
            assertNull(link.bind(true));
            link.request.oneWay(false);
            link.request.setLocal(true);
            assertNull(link.bind(true));
        }
    }

    @Test
    void authRequiresCurrentRestMembershipAndRoleEvenWhenTheNameMatches() {
        try (var link = new Link(NodeType.AuthApp, NodeType.RestAPIApp)) {
            link.peer.setName("rest-a");
            assertNull(link.bind(false));
            link.admit(AUTH, REST_A);
            assertNotNull(link.bind(false));
            assertNull(link.bind(true));
            link.admit(AUTH, OTHER);
            assertNull(link.bind(false));
            link.admit(AUTH, REST_B);
            assertNotNull(link.bind(false));
            for (var role : List.of(NodeType.GatewayApp, NodeType.EventBusApp, NodeType.AuthApp)) {
                link.peer.setNodeType(role);
                assertNull(link.bind(false));
            }
        }
    }

    @Test
    void anAllowedUriDoesNotAuthorizeAnotherRoleOrTarget() {
        try (var link = new Link(NodeType.RestAPIApp, NodeType.AuthApp)) {
            link.admit(REST_A, AUTH);
            assertNotNull(link.bind(true));
            for (var role : List.of(NodeType.GatewayApp, NodeType.EventBusApp, NodeType.AuthApp)) {
                context.setNodeType(role);
                assertNull(link.bind(true));
            }
            context.setNodeType(NodeType.RestAPIApp);
            link.peer.setNodeType(NodeType.RestAPIApp);
            assertNull(link.bind(true));
        }
    }

    @Test
    void repliesMustMatchTheRequestAndTheOriginalAdmission() {
        try (var link = new Link(NodeType.RestAPIApp, NodeType.AuthApp)) {
            link.admit(REST_A, AUTH);
            var route = link.bind(true);
            assertNotNull(route);
            var reply = link.request.copy();
            reply.setSocket(link.socket);
            reply.setNodeId(link.peer.id());
            reply.setCode(TcpMessageCode.TCP_COM_EVENT_BUS_RESPONSE).setStatus(AsyncMessageStatus.SUCCEEDED);
            assertFalse(route.accepts(reply));
            reply.setTerminated(true);
            assertTrue(route.accepts(reply));
            reply.setSocket(null);
            assertFalse(route.accepts(reply));
            reply.setSocket(link.socket);
            reply.setTopic(TOPIC + ".other");
            assertFalse(route.accepts(reply));
            reply.setTopic(TOPIC);
            reply.setId("unrelated");
            assertFalse(route.accepts(reply));
            reply.setId(link.request.getId());
            reply.setNodeId("another-member");
            assertFalse(route.accepts(reply));
            reply.setNodeId(link.peer.id());
            reply.setCode(TcpMessageCode.TCP_COM_EVENT_BUS_REQUEST_FAIL);
            assertFalse(route.accepts(reply));
            reply.setStatus(AsyncMessageStatus.FAILED);
            assertTrue(route.accepts(reply));
            link.admit(REST_A, AUTH);
            assertFalse(route.accepts(reply));
            var current = link.bind(true);
            assertNotNull(current);
            link.peer.setComSocket(null);
            assertNull(link.bind(true));
        }
    }

    private static Context newContext(NodeType role) {
        var config = AppRookConfig.defaultConfig();
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        var local = new Context(config) {};
        local.setId("local");
        local.setNodeType(role);
        return local;
    }

    @AfterEach
    void shutDown() {
        if (context == null) return;
        context.getContextEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
        context.getWorkerEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
    }

    // Model the identity already verified by discovery, without opening a network connection.
    private final class Link implements AutoCloseable {
        final Cluster cluster = new Cluster();
        final ClusterNode peer = new ClusterNode();
        final TCPMessageSocket socket = new TCPMessageSocket() {
            @Override public boolean isActive() { return isOpen(); }
        };
        final EventBusMessage request = new EventBusMessage("request").setTopic(TOPIC)
                .setCode(TcpMessageCode.TCP_COM_EVENT_BUS_REQUEST);
        final EventBusConfig.SessionValidation policy = config(settings()).getSessionValidation();
        MemberConnection connection;
        long generation;

        Link(NodeType localRole, NodeType peerRole) {
            context = newContext(localRole);
            peer.setId("peer");
            peer.setNodeType(peerRole);
            peer.setComSocket(socket);
            cluster.setContext(context);
            cluster.setNodes(Map.of(peer.id(), peer));
            cluster.setDiscoverySpi(new TCPDiscovery(context, new DiscoveryConfig()) {
                @Override public MemberConnection currentMemberConnection(String id, TCPMessageSocket channel) {
                    return peer.id().equals(id) && channel == socket ? connection : null;
                }
            });
        }

        void admit(String localUri, String remoteUri) {
            connection = new MemberConnection(localUri, remoteUri, peer.id(), ++generation, socket);
        }

        SessionRoute bind(boolean outbound) {
            return SessionRoute.bind(cluster, policy, request, peer, socket, outbound);
        }

        @Override public void close() {
            socket.unsafe().closeForcibly();
        }
    }
}
