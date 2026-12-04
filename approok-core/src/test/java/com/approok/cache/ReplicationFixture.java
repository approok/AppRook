package com.approok.cache;

import com.approok.core.Context;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.*;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.*;
import com.approok.core.log.Logger;
import com.approok.core.message.*;
import com.approok.core.socket.spi.*;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.core.type.*;
import org.apache.commons.lang3.SerializationUtils;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

final class ReplicationFixture implements AutoCloseable {
    record Timer(long at, Handler<Void> handler) {}
    record Sent(ClusterNode node, TCPMessageSocket socket, CacheMessage<?> message, Handler<AbstractInteractMessage> reply) {}
    final AtomicLong now = new AtomicLong();
    final Map<Long, Timer> timers = new ConcurrentHashMap<>();
    final Deque<Handler<Void>> tasks = new java.util.concurrent.ConcurrentLinkedDeque<>();
    final List<Sent> sent = new java.util.concurrent.CopyOnWriteArrayList<>();
    final Set<String> cancelledRequests = ConcurrentHashMap.newKeySet();
    final List<TCPMessageSocket> sockets = new ArrayList<>();
    final Cluster cluster = new Cluster();
    final Context context;
    final TestCaching caching;
    final Cache<Object> cache;
    long timerSequence;
    RuntimeException sendFailure;
    RuntimeException schedulingFailure;
    boolean deterministicWorkers;
    RuntimeException timerFailure;
    Promise<Void> creation;
    Handler<AbstractInteractMessage> syncReply;
    boolean storeNode = true;
    Set<String> storeNodeIds;
    java.util.function.Consumer<Sent> transport;

    final class TestCaching extends Caching {
        final CacheReplicationQueue queue;
        TestCaching(int limit) { super(cluster); queue = new CacheReplicationQueue(this, now::get, limit); }
        @Override CacheReplicationQueue replicationQueue() { return queue; }
        @Override public boolean isStoreNode(WiCache<?> cache) { return storeNode; }
        @Override public List<ClusterNode> getStoreNodes(WiCache<?> cache, boolean local) {
            return cluster.getNodes().values().stream()
                    .filter(node -> storeNodeIds == null || storeNodeIds.contains(node.id()))
                    .filter(node -> local || !context.id().equals(node.id())).toList();
        }
        @Override protected Future<Void> createRemoteCache(ClusterNode node, WiCache<?> cache) {
            return creation == null ? super.createRemoteCache(node, cache) : creation;
        }
    }

    ReplicationFixture() { this("primary", 64); }
    ReplicationFixture(String id, int limit) { this(id, limit, null); }
    ReplicationFixture(String id, int limit, java.nio.file.Path directory) {
        this(id, limit, directory, context -> {});
    }
    ReplicationFixture(String id, int limit, java.nio.file.Path directory, java.util.function.Consumer<Context> configure) {
        AppRookConfig config = new AppRookConfig();
        if (directory != null) config.setCachePersistenceDirectory(directory.toString());
        config.setContextThreadCount(1); config.setWorkerThreadCount(1);
        Logger quiet = (Logger) Proxy.newProxyInstance(Logger.class.getClassLoader(), new Class<?>[]{Logger.class},
                (proxy, method, arguments) -> method.getReturnType() == Logger.class ? proxy : null);
        context = new Context(config) {
            @Override public Caching caching() { return ReplicationFixture.this.caching; }
            @Override public Logger logger() { return quiet; }
            @Override public void runOnContext(Handler<Void> action) {
                if (schedulingFailure != null) { RuntimeException error = schedulingFailure; schedulingFailure = null; throw error; }
                tasks.addLast(action);
            }
            @Override public void runOnWorker(Handler<Void> action) {
                if (deterministicWorkers) runOnContext(action);
                else super.runOnWorker(action);
            }
            @Override public long timer(Handler<Void> action, long delay) {
                if (timerFailure != null) { RuntimeException error = timerFailure; timerFailure = null; throw error; }
                long id = ++timerSequence;
                timers.put(id, new Timer(now.get() + TimeUnit.MILLISECONDS.toNanos(delay), action)); return id;
            }
            @Override public void cancel(long id) { timers.remove(id); }
        };
        context.setId(id); context.setName(directory == null ? id : "durable-node");
        cluster.setContext(context); cluster.setNodes(new ConcurrentHashMap<>()); cluster.setClusterConfig(new ClusterConfig());
        cluster.getNodes().put(id, context); context.cluster(cluster);
        caching = new TestCaching(limit);
        CommunicationSpiConfig spiConfig = new CommunicationSpiConfig(); spiConfig.setMessageResponseTimeout(100);
        cluster.setCommunicationSpi(new CommunicationSpi(context, cluster, spiConfig) {
            @Override public void send(ClusterNode node, AbstractInteractMessage message, Handler<AbstractInteractMessage> reply) {
                message.setNodeId(context.id());
                if (message.getCode() == TcpMessageCode.TCP_COM_CACHE_SYNC_REQUEST) { syncReply = reply; return; }
                CacheMessage<?> wire = SerializationUtils.deserialize(SerializationUtils.serialize(message.copy()));
                Sent delivery = new Sent(node, node.getComSocket(), wire, reply); sent.add(delivery);
                if (transport != null) transport.accept(delivery);
                if (sendFailure != null) { RuntimeException error = sendFailure; sendFailure = null; throw error; }
            }
            @Override public void cancelRequest(String id) { cancelledRequests.add(id); }
        });
        try { configure.accept(context); cache = cache("data"); }
        catch (RuntimeException error) {
            caching.closeReplication();
            context.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
            context.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
            throw error;
        }
    }

    Cache<Object> cache(String name) {
        Cache<Object> created = new Cache<>(cluster, context) {{ config = new CacheConfig<>(name); }};
        created.setName(name); created.setPrimaryNodeId("primary");
        created.getConfig().getReplication().setMaxAttempts(3).setRetryDelayMs(10).setMaxRetryDelayMs(50);
        caching.addCache(created); return created;
    }
    ClusterNode node(String id, boolean active) {
        ClusterNode node = new ClusterNode(); node.setId(id); node.setName(id);
        if (active) node.setComSocket(socket());
        cluster.getNodes().put(id, node); return node;
    }
    TCPMessageSocket socket() {
        TCPMessageSocket socket = new TCPMessageSocket() { @Override public boolean isActive() { return true; } };
        sockets.add(socket); return socket;
    }
    void ready(ClusterNode node) {
        if (node.getComSocket() == null) node.setComSocket(socket());
        caching.getTopologyChangeHandler().topologyChanged(TopologyChangeEventType.NODE_RECONNECTED, node); run();
    }
    void run() {
        for (int steps = 0; !tasks.isEmpty(); steps++) {
            if (steps > 10_000) throw new AssertionError("Outbox did not yield");
            tasks.removeFirst().handle(null);
        }
    }
    void nextTimer() {
        Map.Entry<Long, Timer> first = timers.entrySet().stream().min(Comparator.comparingLong(entry -> entry.getValue().at())).orElseThrow();
        timers.remove(first.getKey()); now.set(Math.max(now.get(), first.getValue().at()));
        first.getValue().handler().handle(null); run();
    }
    void ack(int index) { ack(index, List.of()); }
    void ack(int index, List<Object> removed) { sent.get(index).reply().handle(success(index, removed)); run(); }
    void fail(int index, Throwable error) { sent.get(index).reply().handle(new TCPMessage(error)); run(); }
    TCPMessage success(int index, List<Object> removed) {
        CacheMessage<Object> inner = new CacheMessage<>();
        inner.setDurableReceipt(sent.get(index).message().isDurableReplication());
        inner.setPrimaryTerm(sent.get(index).message().getPrimaryTerm()); inner.setPrimaryIdentity(sent.get(index).message().getPrimaryIdentity());
        inner.setReplicationStream(sent.get(index).message().getReplicationStream());
        inner.setReplicationSequence(sent.get(index).message().getReplicationSequence());
        Buffer keys = Buffer.buffer(SerializationUtils.serialize(new ArrayList<>(removed)));
        try { inner.setPayload(keys); } finally { keys.release(); }
        Buffer body = inner.serialize();
        try {
            TCPMessage reply = new TCPMessage(body); reply.setStatus(AsyncMessageStatus.SUCCEEDED);
            return reply;
        } finally { body.release(); }
    }
    AsyncResult<?> apply(int index, ReplicationFixture receiver) {
        CacheMessage<?> message = sent.get(index).message();
        List<AsyncResult<?>> replies = new ArrayList<>();
        if (message.getCode() == TcpMessageCode.TCP_COM_CACHE_PUT)
            receiver.caching.getCacheMessageHandler().put(message, replies::add);
        else receiver.caching.getCacheMessageHandler().remove(message, replies::add);
        if (replies.size() != 1) throw new AssertionError("Receiver did not reply exactly once");
        return replies.getFirst();
    }
    @Override public void close() {
        caching.closeReplication();
        sockets.forEach(socket -> socket.unsafe().closeForcibly());
        context.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
        context.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
    }
}
