package com.approok.cache;

import com.approok.cache.query.expr.CacheQuery;
import com.approok.core.Context;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.*;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.*;
import com.approok.core.message.*;
import com.approok.core.socket.spi.*;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.core.type.*;
import org.apache.commons.lang3.SerializationUtils;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class CacheCompletionTest {
    Context context;
    Cluster cluster;
    Cache<String> cache;
    List<ClusterNode> targets = new ArrayList<>();
    List<AbstractInteractMessage> messages = new ArrayList<>();
    List<Handler<AbstractInteractMessage>> callbacks = new ArrayList<>();
    List<TCPMessageSocket> sockets = new ArrayList<>();

    @BeforeEach void setup() {
        AppRookConfig config = new AppRookConfig();
        config.setContextThreadCount(1); config.setWorkerThreadCount(1);
        context = new Context(config) {
            final Caching caching = new Caching(this) {
                @Override public boolean isStoreNode(WiCache<?> cache) { return true; }
                @Override public List<ClusterNode> getStoreNodes(WiCache<?> cache, boolean local) {
                    return targets.stream().filter(node -> local || !node.id().equals("local")).toList();
                }
            };
            @Override public Caching caching() { return caching; }
            @Override public void runOnContext(Handler<Void> action) { action.handle(null); }
            @Override public long timer(Handler<Void> action, long delay) { return 0; }
        };
        context.setId("local");
        cluster = new Cluster(); cluster.setContext(context);
        cluster.setNodes(new java.util.concurrent.ConcurrentHashMap<>());
        cluster.getNodes().put(context.id(), context);
        context.caching().setCluster(cluster);
        cluster.setCommunicationSpi(new CommunicationSpi(context, cluster, new CommunicationSpiConfig()) {
            @Override public void send(ClusterNode node, AbstractInteractMessage message, Handler<AbstractInteractMessage> handler) {
                messages.add(message);
                callbacks.add(reply -> {
                    if (reply.failed()) { handler.handle(reply); return; }
                    CacheMessage<?> ack = new CacheMessage<>();
                    Buffer payload = reply.getPayload();
                    try {
                        if (payload != null && payload.length() > 0) ack = SerializationUtils.deserialize(payload.getBytes());
                    } finally { if (payload != null) payload.release(); }
                    ack.setReplicationStream(((CacheMessage<?>) message).getReplicationStream());
                    ack.setReplicationSequence(((CacheMessage<?>) message).getReplicationSequence());
                    Buffer wire = ack.serialize();
                    try { handler.handle(new TCPMessage(wire).setStatus(AsyncMessageStatus.SUCCEEDED)); }
                    finally { wire.release(); }
                });
            }
        });
        cache = new Cache<>(cluster, context) {{ this.config = new CacheConfig<>(); }};
        cache.setName("test"); cache.setPrimaryNodeId("local");
        ((CacheConfig<String>) cache.getConfig()).setCacheMode(CacheMode.PARTITIONED);
        cache.getConfig().getReplication().setMaxAttempts(1);
    }

    @AfterEach void cleanup() {
        context.caching().closeReplication();
        sockets.forEach(socket -> socket.unsafe().closeForcibly());
        context.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
        context.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
    }

    @Test void localPutAndRemoveNeverFallThroughToRemoteOperations() {
        targets.add(remote("remote", true));
        ((CacheConfig<String>) cache.getConfig()).setCacheMode(CacheMode.LOCAL);
        Future<String> put = assertDoesNotThrow(() -> cache.put("key", "value"));
        assertTrue(put.succeeded());
        Future<List<Object>> remove = cache.remove(CacheQuery.all());
        assertTrue(remove.succeeded()); assertEquals(List.of("key"), remove.result());
        assertTrue(messages.isEmpty()); assertTrue(cache.store().isEmpty());
    }

    @Test void fanoutWaitsForEveryDistinctNodeAndKeepsFailureDespiteDuplicateReplies() {
        targets.add(context); targets.add(remote("one", true)); targets.add(remote("two", true));
        Future<String> result = cache.put("key", "value");
        AtomicInteger completed = new AtomicInteger(); result.onComplete(ignored -> completed.incrementAndGet());
        assertEquals(2, messages.size());
        assertNotEquals(messages.get(0).getId(), messages.get(1).getId());
        Throwable failure = new IllegalStateException("node failed");
        callbacks.get(0).handle(new TCPMessage(failure));
        callbacks.get(0).handle(success());
        assertFalse(result.isComplated());
        callbacks.get(1).handle(success()); callbacks.get(1).handle(success());
        assertTrue(result.failed()); assertSame(failure, result.cause()); assertEquals(1, completed.get());
    }

    @Test void remotePutDoesNotAcknowledgeBeforeReplicationCompletes() {
        targets.add(remote("one", true)); targets.add(remote("two", true));
        List<AsyncResult<Void>> replies = new ArrayList<>();
        cache.putFromRemote("key", "value", replies::add);
        assertTrue(replies.isEmpty());
        callbacks.get(0).handle(success());
        assertTrue(replies.isEmpty());
        callbacks.get(1).handle(new TCPMessage(new IllegalStateException("replication failed")));
        callbacks.get(1).handle(success());
        assertEquals(1, replies.size()); assertTrue(replies.getFirst().failed());
    }

    @Test void removalCombinesLocalAndRemoteKeysAndCompletesOnceWithOfflineTargets() {
        targets.add(context); targets.add(remote("one", true)); targets.add(remote("offline", false));
        cache.store().put("local-key", "value");
        Future<List<Object>> result = cache.remove(CacheQuery.all());
        assertFalse(result.isComplated());
        assertEquals(TcpMessageCode.TCP_COM_CACHE_REMOVE, messages.getFirst().getCode());
        assertEquals(2, cache.getRemoteQueue().size());
        callbacks.getFirst().handle(removal("remote-key"));
        callbacks.getFirst().handle(new TCPMessage(new IllegalStateException("late")));
        assertTrue(result.succeeded());
        assertEquals(Set.of("local-key", "remote-key"), new HashSet<>(result.result()));
    }

    @Test void removalFailureDoesNotBecomeNullSuccessOrRemainPending() {
        targets.add(remote("one", true));
        Future<List<Object>> result = cache.remove(CacheQuery.all());
        Throwable failure = new IllegalStateException("remove failed");
        callbacks.getFirst().handle(new TCPMessage(failure));
        assertTrue(result.failed()); assertSame(failure, result.cause());
    }

    @Test void missingStoresFailMutationsButEmptySynchronizationCompletes() {
        assertInstanceOf(NoStoreNodeException.class, cache.put("key", "value").cause());
        assertInstanceOf(NoStoreNodeException.class, cache.remove(CacheQuery.all()).cause());
        AtomicInteger completed = new AtomicInteger();
        cache.syncCacheDataToRemotes(result -> { assertTrue(result.succeeded()); completed.incrementAndGet(); });
        cache.putAllToRemote(remote("one", true), result -> { assertTrue(result.succeeded()); completed.incrementAndGet(); });
        assertEquals(2, completed.get());
    }

    @Test void bulkSynchronizationDoesNotHideRemoteFailure() {
        cache.store().put("a", "a"); cache.store().put("b", "b");
        List<AsyncResult<Void>> results = new ArrayList<>();
        cache.putAllToRemote(remote("one", true), results::add);
        callbacks.get(0).handle(new TCPMessage(new IllegalStateException("failed")));
        assertEquals(1, callbacks.size(), "Writes to the same node remain ordered");
        assertEquals(1, results.size()); assertTrue(results.getFirst().failed());
        assertEquals(2, cache.getRemoteQueue().size(), "Failed and subsequent writes remain inspectable");
    }

    private ClusterNode remote(String id, boolean active) {
        ClusterNode node = new ClusterNode(); node.setId(id);
        if (active) {
            TCPMessageSocket socket = new TCPMessageSocket() { @Override public boolean isActive() { return true; } };
            sockets.add(socket); node.setComSocket(socket);
        }
        cluster.getNodes().put(id, node);
        return node;
    }
    private TCPMessage success() { return (TCPMessage) new TCPMessage().setStatus(AsyncMessageStatus.SUCCEEDED); }
    private TCPMessage removal(String key) {
        CacheMessage<String> inner = new CacheMessage<>();
        inner.setPayload(Buffer.buffer(SerializationUtils.serialize(new ArrayList<>(List.of(key)))));
        return (TCPMessage) new TCPMessage(inner.serialize()).setStatus(AsyncMessageStatus.SUCCEEDED);
    }
}
