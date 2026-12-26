package com.approok.core.cluster.discovery;

import com.approok.core.app.AppRookConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.SecurityProfile;
import com.approok.core.async.*;
import com.approok.core.async.Future;
import com.approok.core.cluster.*;
import com.approok.core.message.*;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpi;
import com.approok.core.socket.tcp.*;
import com.approok.core.type.TcpMessageCode;
import org.junit.jupiter.api.*;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class TCPDiscoveryCompletionTest {
    EventBusApplication context;
    List<Handler<Void>> timers = new CopyOnWriteArrayList<>();
    Set<Long> cancelled = ConcurrentHashMap.newKeySet();
    TCPClient client;

    @BeforeEach void setup() throws Exception {
        AppRookConfig config = new AppRookConfig();
        config.setSecurityProfile(SecurityProfile.DEVELOPMENT);
        config.setContextThreadCount(1); config.setWorkerThreadCount(1);
        context = new EventBusApplication("local", config) {
            @Override public long timer(Handler<Void> action, long delay) { timers.add(action); return timers.size(); }
            @Override public void cancel(long id) { cancelled.add(id); }
        };
        var ready = new CompletableFuture<Void>();
        context.deploy(result -> {
            if (result.succeeded()) ready.complete(null);
            else ready.completeExceptionally(result.cause());
        });
        ready.get(5, TimeUnit.SECONDS);
        timers.clear();
        cancelled.clear();
        context.setId("local"); context.setClusterName("test");
        Cluster cluster = new Cluster(); cluster.setContext(context); cluster.setNodes(new ConcurrentHashMap<>());
        cluster.setClusterConfig(new ClusterConfig()); context.cluster(cluster);
        cluster.setCommunicationSpi(new CommunicationSpi(context, cluster, cluster.getClusterConfig().getCommunicationSpiConfig()));
    }

    @AfterEach void cleanup() throws Exception {
        if (client != null) client.close();
        context.cluster(null);
        var stopped = new CompletableFuture<Void>();
        context.stopApplication(result -> {
            if (result.succeeded()) stopped.complete(null);
            else stopped.completeExceptionally(result.cause());
        });
        stopped.get(5, TimeUnit.SECONDS);
        context.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
        context.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
    }

    @Test void connectRemainsPendingUntilJoinAndLateTimeoutCannotReplaceSuccess() throws Exception {
        Promise<SocketAddress> join = Promise.promise();
        TCPDiscovery discovery = discovery(join);
        try (ServerSocket server = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            server.setSoTimeout(3000);
            Future<TCPClient> result = connect(discovery, server);
            try (Socket accepted = server.accept()) {
                accepted.setSoTimeout(3000); assertTrue(accepted.getInputStream().read() >= 0);
                client.getChannel().eventLoop().submit(() -> {}).syncUninterruptibly();
                assertFalse(result.isComplated(), "TCP connect must not acknowledge cluster membership");
                AtomicInteger calls = new AtomicInteger(); result.onComplete(ignored -> calls.incrementAndGet());
                ((TCPMessageSocket) client.getChannel()).handler().handle(new TCPMessage());
                assertFalse(result.isComplated());
                join.complete(client.getRemoteAddress());
                assertTrue(result.succeeded()); assertSame(client, result.result());
                assertTrue(discovery.mDiscoveryRequests.isEmpty()); assertTrue(cancelled.contains(1L));
                timers.getFirst().handle(null);
                assertTrue(result.succeeded()); assertEquals(1, calls.get());
            }
        }
    }

    @Test void timeoutWinsAgainstLateJoinAndCleansPendingRegistration() throws Exception {
        Promise<SocketAddress> join = Promise.promise();
        TCPDiscovery discovery = discovery(join);
        try (ServerSocket server = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            server.setSoTimeout(3000);
            Future<TCPClient> result = connect(discovery, server);
            try (Socket accepted = server.accept()) {
                accepted.setSoTimeout(3000); assertTrue(accepted.getInputStream().read() >= 0);
                client.getChannel().eventLoop().submit(() -> {}).syncUninterruptibly();
                ((TCPMessageSocket) client.getChannel()).handler().handle(new TCPMessage());
                timers.getFirst().handle(null);
                Throwable timeout = result.cause();
                assertNotNull(timeout); assertTrue(result.failed());
                join.complete(client.getRemoteAddress());
                assertSame(timeout, result.cause()); assertTrue(discovery.mDiscoveryRequests.isEmpty());
            }
        }
    }

    @Test void malformedAndRejectedJoinMessagesFailInsteadOfHanging() {
        TCPDiscovery discovery = new TCPDiscovery(context, new DiscoveryConfig());
        Throwable failure = new IllegalStateException("join rejected");
        TCPMessage rejected = new TCPMessage(failure).setCode(TcpMessageCode.TCP_JOIN_CLUSTER_DONE);
        assertSame(failure, discovery.receiveRemoteServerMessage(rejected).cause());
        TCPMessage malformed = new TCPMessage().setCode(TcpMessageCode.TCP_JOIN_CLUSTER_DONE);
        assertTrue(discovery.receiveRemoteServerMessage(malformed).failed());
        TCPMessage response = new TCPMessage(failure).setCode(TcpMessageCode.TCP_DISCOVERY_RESPONE);
        assertSame(failure, discovery.receiveRemoteServerMessage(response).cause());
    }

    @Test void discoveryMembershipPreservesPersistentCacheIdentity() throws Exception {
        context.setName("node"); context.setCacheReplicationIdentity("persistent-node");
        context.setComAddress(SocketAddress.inetSocketAddress(12345, "127.0.0.1"));
        context.setNodeType(com.approok.core.type.NodeType.EventBusApp);
        context.setAddresses(List.of("127.0.0.1")); context.setAttributes(new HashMap<>());
        TCPDiscovery discovery = new TCPDiscovery(context, new DiscoveryConfig());
        var entry = discovery.generateJoinRequest().getJsonObject(0);
        assertEquals("persistent-node", ClusterNode.fromJson(entry).getCacheReplicationIdentity());
        assertEquals("persistent-node", ClusterNode.fromJson(context.toJson()).getCacheReplicationIdentity());
    }

    private TCPDiscovery discovery(Promise<SocketAddress> join) {
        return new TCPDiscovery(context, new DiscoveryConfig()) {
            @Override Future<SocketAddress> receiveRemoteServerMessage(AbstractInteractMessage ignored) { return join; }
        };
    }
    private Future<TCPClient> connect(TCPDiscovery discovery, ServerSocket server) {
        NetworkClientConfig config = new NetworkClientConfig();
        config.setReconnectAttempts(0); config.setSsl(false);
        client = new TCPClient(context, config).setRemoteAddress(SocketAddress.inetSocketAddress(server.getLocalPort(), "127.0.0.1"));
        client.setEventLoopGroup(context.getContextEventLoopGroup());
        return discovery.discoveryRemoteServer(client);
    }
}
