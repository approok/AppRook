package com.approok.cache;

import com.approok.core.Context;
import com.approok.core.app.AppRookConfig;
import com.approok.core.app.SecurityProfile;
import com.approok.core.async.Future;
import com.approok.core.cluster.Cluster;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.JsonObject;
import com.approok.core.message.TCPMessage;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpi;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.socket.tcp.TCPClient;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.core.type.CacheMode;
import com.approok.core.type.NodeType;
import com.approok.core.type.TcpMessageCode;
import com.approok.core.type.TopologyChangeEventType;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.util.ReferenceCountUtil;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.approok.cache.query.expr.Q.key;
import static java.nio.file.StandardOpenOption.*;

/**
 * Standalone JVM with production TCP/SPI/cache/timers; stdin controls only setup and public API calls.
 * Membership is supplied by the test instead of a discovery server. Socket closure marks replication
 * unavailable without electing a new primary: these tests cover reconnect/recovery, not discovery/failover.
 */
public final class TcpCacheNodeProcess {
    static final String PREFIX = "@@CACHE@@";
    private final NodeContext context;
    private final Cluster cluster = new Cluster();
    private final CommunicationSpi spi;
    private final ObservedCache cache;
    private final Cache<Object> local;
    private final Map<String, Future<?>> operations = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> completions = new ConcurrentHashMap<>();
    private final List<TCPClient> clients = new ArrayList<>();
    private final Path audit;
    private int operationId;
    private volatile String fault;
    private volatile int faultCode;

    private static final class NodeContext extends Context {
        NodeContext(AppRookConfig config) { super(config); }
        void installCaching(Caching service) { caching = service; }
    }

    private final class ObservedCache extends Cache<Object> {
        ObservedCache(CacheMode mode) {
            super(cluster, context);
            config = new CacheConfig<>("data").setCacheMode(mode)
                    .setCacheGroup(CacheGroup.attribute("storesCache", "true"))
                    .setStoreGroup(CacheGroup.attribute("storesCache", "true"));
            config.getReplication().setMaxAttempts(8).setRetryDelayMs(80).setMaxRetryDelayMs(200);
            setName("data"); setPrimaryNodeId("primary");
            addEntryUpdateListeners((event, key, before, value) -> record(new JsonObject()
                    .put("kind", "notify").put("key", key).put("value", value)));
        }
        @Override public JsonObject toJsonObject() {
            return super.toJsonObject().put("type", Cache.class.getName());
        }
        @Override synchronized Object applyReplication(CacheMessage<?> message) {
            int code = message.getCode(); long sequence = message.getReplicationSequence();
            var old = durableStore.state().receipts.get(message.getReplicationStream());
            Object result = super.applyReplication(message);
            boolean applied = old == null || sequence > old.sequence();
            record(new JsonObject().put("kind", "receive").put("sequence", sequence)
                    .put("stream", message.getReplicationStream()).put("code", code)
                    .put("applied", applied).put("result", result).put("value", message.getValue()));
            String action = fault;
            if (applied && action != null && code == faultCode) {
                fault = null;
                if (action.equals("crash")) Runtime.getRuntime().halt(79); // Durable apply, no ACK yet.
                if (action.equals("dropAck")) {
                    // Discard exactly the next ACK at the real channel's outbound boundary.
                    message.getSocket().pipeline().addLast("drop-test-ack", new ChannelOutboundHandlerAdapter() {
                        @Override public void write(ChannelHandlerContext ctx, Object message, ChannelPromise promise) {
                            ctx.pipeline().remove(this); ReferenceCountUtil.release(message); promise.setSuccess();
                            record(new JsonObject().put("kind", "droppedAck").put("sequence", sequence));
                        }
                    });
                }
            }
            return result;
        }
    }

    private TcpCacheNodeProcess(String id, int port, Path root, CacheMode mode, int responseTimeoutMillis) throws Exception {
        audit = root.resolve("audit.jsonl");
        AppRookConfig config = new AppRookConfig(); config.setContextThreadCount(2); config.setWorkerThreadCount(2);
        config.setSecurityProfile(SecurityProfile.DEVELOPMENT);
        config.setCachePersistenceDirectory(root.resolve("journal").toString());
        context = new NodeContext(config); context.setId(id); context.setName(id); context.setNodeType(NodeType.EventBusApp);
        context.setJoinTime(System.currentTimeMillis()); context.setAttributes(Map.of("storesCache", Boolean.toString(!id.equals("client"))));
        cluster.setContext(context); cluster.setName("tcp-cache-test"); cluster.setClusterConfig(new ClusterConfig());
        cluster.setNodes(new ConcurrentHashMap<>()); cluster.getNodes().put(id, context); context.cluster(cluster);
        context.installCaching(new Caching(cluster) {
            @Override public Future<com.approok.core.buffer.Buffer> receivePartitionTransfer(
                    com.approok.core.message.AbstractInteractMessage message) {
                if ("rejectInstall".equals(fault)) {
                    var body = message.getPayload();
                    try {
                        if ("INSTALL".equals(body.toJsonObject().getString("step"))) {
                            fault = null;
                            return Future.failedFuture("Injected partition install rejection");
                        }
                    } finally { body.release(); }
                }
                return super.receivePartitionTransfer(message);
            }
        });
        cluster.setTopologyChangeHandler(context.caching().getTopologyChangeHandler());
        CommunicationSpiConfig spiConfig = new CommunicationSpiConfig(SocketAddress.inetSocketAddress(port, "127.0.0.1"));
        spiConfig.setSsl(false); spiConfig.setMessageResponseTimeout(responseTimeoutMillis); spiConfig.setReconnectAttempts(0);
        spi = new CommunicationSpi(context, cluster, spiConfig); cluster.setCommunicationSpi(spi);
        spi.onClientClosed(this::disconnected);
        cache = new ObservedCache(mode); context.caching().addCache(cache);
        local = new Cache<>(cluster, context) {{ this.config = new CacheConfig<>("local").setCacheMode(CacheMode.LOCAL); }};
        local.setName("local"); local.setPrimaryNodeId(id); context.caching().addCache(local);
        CompletableFuture<Void> started = new CompletableFuture<>();
        spi.start(reply -> { if (reply.failed()) started.completeExceptionally(reply.cause()); else started.complete(null); });
        started.get(10, TimeUnit.SECONDS);
    }

    private synchronized void record(JsonObject event) {
        try (FileChannel file = FileChannel.open(audit, CREATE, WRITE, APPEND)) {
            ByteBuffer bytes = StandardCharsets.UTF_8.encode(event.encode() + "\n");
            while (bytes.hasRemaining()) file.write(bytes);
            file.force(true);
        } catch (Exception error) { throw new IllegalStateException(error); }
    }

    private void disconnected(TCPMessageSocket socket) {
        for (var node : cluster.getNodes().values()) if (node.getComSocket() == socket)
            context.caching().replicationQueue().nodeUnavailable(node.id());
    }

    private JsonObject info() {
        return new JsonObject().put("id", context.id()).put("port", spi.getLocalAddress().port())
                .put("identity", context.getCacheReplicationIdentity()).put("joinTime", context.getJoinTime())
                .put("pid", ProcessHandle.current().pid());
    }

    private void peer(JsonObject info) {
        ClusterNode node = new ClusterNode(); String id = info.getString("id"); node.setId(id); node.setName(id);
        node.setNodeType(NodeType.EventBusApp); node.setAttributes(Map.of("storesCache", Boolean.toString(!id.equals("client"))));
        node.setCacheReplicationIdentity(info.getString("identity")); node.setJoinTime(info.getLong("joinTime"));
        node.setComAddress(SocketAddress.inetSocketAddress(info.getInteger("port"), "127.0.0.1"));
        cluster.getNodes().put(id, node);
    }

    private void connect(String id) throws Exception {
        ClusterNode node = cluster.getNodeById(id);
        TCPClient client = new TCPClient(context, spi.getConfig().getClientConfig(), context.getWorkerEventLoopGroup());
        clients.add(client); CompletableFuture<Void> connected = new CompletableFuture<>();
        client.connect(node.getComAddress()).onSuccess(socket -> {
            socket.handler(message -> spi.getMessageReceiveHandler().handle(message));
            socket.closeFuture().addListener(ignored -> disconnected(socket)); node.setComSocket(socket);
            TCPMessage hello = new TCPMessage(); hello.setCode(TcpMessageCode.TCP_CLUSTER_NODE_COM_SOCKET_CREATED);
            spi.send(node, hello, 5000, reply -> {
                if (reply.failed()) connected.completeExceptionally(reply.cause());
                else {
                    cluster.getTopologyChangeHandler().topologyChanged(TopologyChangeEventType.NODE_RECONNECTED, node);
                    connected.complete(null);
                }
            });
        }).onFailure(connected::completeExceptionally);
        connected.get(8, TimeUnit.SECONDS);
    }

    private JsonObject operation(Future<?> result) {
        String id = Integer.toString(++operationId); AtomicInteger count = new AtomicInteger();
        operations.put(id, result); completions.put(id, count); result.onComplete(ignored -> count.incrementAndGet());
        return new JsonObject().put("operation", id);
    }

    private JsonObject state() {
        JsonObject connections = new JsonObject();
        cluster.getNodes().forEach((id, node) -> {
            if (!id.equals(context.id())) connections.put(id, node.getComSocket() != null && node.getComSocket().isActive());
        });
        List<Map<String, Object>> pending = new ArrayList<>();
        cache.getRemoteQueue().entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            var item = entry.getValue(); var message = item.getMessage();
            pending.add(Map.of("sequence", message.getReplicationSequence(), "code", message.getCode(),
                    "attempts", item.getAttempts(), "blocked", item.isBlocked(), "stream", message.getReplicationStream()));
        });
        return new JsonObject().put("data", new HashMap<>(cache.store())).put("pending", pending).put("connections", connections);
    }

    private final Map<Integer, PartitionPrimaryJournal> shards = new ConcurrentHashMap<>();
    private volatile PartitionedCache<String> partitioned;

    private static CacheConfig<String> placementConfig(JsonObject request) {
        return new CacheConfig<String>("inventory").setCacheMode(CacheMode.PARTITIONED)
                .setStoreGroup(CacheGroup.attribute("storesCache", "true"))
                .setPartitioning(new PartitioningConfig().setEnabled(true).setPartitionCount(16)
                        .setMinStoreNodes(2).setLayoutAuthorityIdentity(request.getString("authority")));
    }

    private JsonObject command(JsonObject request) throws Exception {
        Cache<Object> selected = "local".equals(request.getString("cache")) ? local : cache;
        switch (request.getString("command")) {
            case "peer": peer(request.getJsonObject("peer")); return info();
            case "connect": connect(request.getString("peer")); return state();
            case "disconnect": cluster.getNodeById(request.getString("peer")).getComSocket().close().sync(); return state();
            case "state": return state();
            case "contextBarrier": {
                for (var executor : context.getContextEventLoopGroup()) executor.submit(() -> {}).sync();
                return state();
            }
            case "sync": {
                com.approok.core.async.Promise<Void> result = com.approok.core.async.Promise.promise();
                context.caching().synchronizeToCluster(reply -> {
                    if (reply.failed()) result.tryFail(reply.cause()); else result.tryComplete();
                });
                return operation(result);
            }
            case "publishPlacement":
            case "resolvePlacement": {
                var placementConfig = placementConfig(request);
                return operation("publishPlacement".equals(request.getString("command"))
                        ? context.caching().publishPartitionPlacement(placementConfig)
                        : context.caching().resolvePartitionPlacement(placementConfig));
            }
            case "openPartitionedData": {
                var opened = com.approok.core.async.Promise.<Void>promise();
                context.caching().openPartitionedCache(placementConfig(request), String.class).onComplete(result -> {
                    if (result.failed()) opened.tryFail(result.cause());
                    else {
                        partitioned = result.result();
                        opened.tryComplete();
                    }
                });
                return operation(opened.future());
            }
            case "putPartitionedData":
                return operation(partitioned.put(request.getValue("key"), request.getString("value")));
            case "getPartitionedData":
                return operation(partitioned.getAsync(request.getValue("key")));
            case "retryPartitionedData":
                return operation(partitioned.retryPendingWrites(request.getInteger("partition")));
            case "provisionShard":
                return operation(context.caching().preparePartitionStore(placementConfig(request), request.getInteger("partition")));
            case "transferShard":
                return operation(context.caching().transferPartitionPrimary(placementConfig(request),
                        request.getInteger("partition"), request.getLong("term"), request.getString("peerIdentity")));
            case "applyShard": {
                var shard = shards.get(request.getInteger("partition"));
                var mutation = new CacheDurableStore.Mutation("entry", "value", null, false, null, null);
                shard.applyReplica(request.getString("peerIdentity"), request.getLong("term"), request.getLong("sequence"), mutation);
                return new JsonObject().put("value", shard.get("entry"));
            }
            case "ackShard": {
                var shard = shards.get(request.getInteger("partition"));
                for (var delivery : shard.pendingDeliveries()) shard.acknowledge(delivery.index);
                return new JsonObject();
            }
            case "openShard": {
                int partition = request.getInteger("partition");
                com.approok.core.async.Promise<Void> result = com.approok.core.async.Promise.promise();
                context.caching().openPartition(placementConfig(request), partition).onComplete(opened -> {
                    if (opened.failed()) result.tryFail(opened.cause());
                    else {
                        shards.put(partition, opened.result());
                        result.tryComplete();
                    }
                });
                return operation(result);
            }
            case "freezeShard": {
                var shard = shards.get(request.getInteger("partition"));
                var fence = shard.freeze(request.getLong("term"), request.getString("peerIdentity"));
                return new JsonObject().put("sequence", fence.sequence());
            }
            case "writeShard": {
                var shard = shards.get(request.getInteger("partition"));
                var mutation = new CacheDurableStore.Mutation("entry", "value", null, false, null, null);
                var delivery = new CacheRemoteQueueEntry(request.getString("peer"), new CacheMessage<>());
                delivery.targetIdentity = request.getString("peerIdentity");
                try {
                    return operation(Future.succeededFuture(shard.commitPrimary(request.getLong("term"), mutation, List.of(delivery))));
                } catch (RuntimeException error) {
                    return operation(Future.failedFuture(error));
                }
            }
            case "get": return new JsonObject().put("value", selected.get(request.getValue("key")));
            case "put": return operation(selected.put(request.getValue("key"), request.getValue("value")));
            case "remove": return operation(selected.remove(key().eq(request.getValue("key")).end()));
            case "seedLocal": selected.putLocal(request.getValue("key"), request.getValue("value")); return state();
            case "getAll": {
                com.approok.core.async.Promise<List<Map.Entry<Object, Object>>> result = com.approok.core.async.Promise.promise();
                selected.getAll(reply -> { if (reply.failed()) result.tryFail(reply.cause()); else result.tryComplete(reply.result()); });
                return operation(result);
            }
            case "result": {
                String id = request.getString("operation"); Future<?> result = operations.get(id);
                Object value = result.result();
                if (value instanceof List<?> list && !list.isEmpty() && list.getFirst() instanceof Map.Entry<?, ?>) {
                    Map<Object, Object> values = new HashMap<>();
                    for (Object item : list) { var entry = (Map.Entry<?, ?>) item; values.put(entry.getKey(), entry.getValue()); }
                    value = values;
                }
                return new JsonObject().put("done", result.isComplated()).put("failed", result.failed())
                        .put("cause", result.cause() == null ? null : result.cause().toString()).put("value", value)
                        .put("completions", completions.get(id).get());
            }
            case "fault": faultCode = request.getInteger("code"); fault = request.getString("action"); return state();
            default: throw new IllegalArgumentException(request.toString());
        }
    }

    public static void main(String[] args) throws Exception {
        try {
            var node = new TcpCacheNodeProcess(args[0], Integer.parseInt(args[1]), Path.of(args[2]),
                    CacheMode.valueOf(args[3]), Integer.parseInt(args[4]));
            System.out.println(PREFIX + node.info().put("ready", true).encode());
            try (BufferedReader input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
                for (String line; (line = input.readLine()) != null;) {
                    try { System.out.println(PREFIX + node.command(new JsonObject(line)).put("ok", true).encode()); }
                    catch (Exception error) {
                        error.printStackTrace(); System.out.println(PREFIX + new JsonObject().put("ok", false).put("error", error.toString()).encode());
                    }
                }
            }
        } catch (Throwable error) {
            error.printStackTrace(); System.exit(2);
        }
        System.exit(0); // Test-owned event loops must not keep an orphan child alive after stdin closes.
    }
}
