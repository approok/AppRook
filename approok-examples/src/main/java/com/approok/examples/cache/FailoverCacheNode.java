package com.approok.examples.cache;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import com.approok.cache.Cache;
import com.approok.cache.CacheConfig;
import com.approok.cache.CacheGroup;
import com.approok.cache.CacheRemoteQueueEntry;
import com.approok.core.app.EventBusApplication;
import com.approok.core.async.Promise;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.core.type.DiscoveryType;
import com.approok.examples.support.ExampleSupport;
import com.approok.web.config.HttpDiscoveryServerConfig;
import com.approok.web.http.discoveryV2.HttpDiscoveryV2;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.util.ReferenceCountUtil;

/** Runs one discovery or cache store JVM under the failover example's launcher. */
final class FailoverCacheNode {

    /** Loopback interface shared by all the example listeners. */
    static final String HOST = "127.0.0.1";
    /** Name of the replicated cache used by the store processes. */
    static final String CACHE = "order-status";
    /** Prefix that distinguishes command replies from runtime log lines. */
    static final String REPORT = "CACHE_FAILOVER ";
    private static final String KEY = "order-42";
    private static final String STORE_ATTRIBUTE = "failover-example-role";
    private final CopyOnWriteArrayList<String> events = new CopyOnWriteArrayList<>();
    private final AtomicInteger intercepted = new AtomicInteger();

    private FailoverCacheNode() {
    }

    /**
     * Deploys the assigned role and accepts cache operations on standard input. Closing
     * the input pipe requests shutdown and releases the application's journal and listeners.
     *
     * @param args node name, cluster name, discovery port, communication port and data directory
     */
    public static void main(String[] args) {
        int exit = 0;
        try {
            new FailoverCacheNode().run(args);
        } catch (Exception failure) {
            failure.printStackTrace(System.err);
            exit = 1;
        }
        System.exit(exit);
    }

    private void run(String[] args) throws Exception {
        String name = args[0];
        boolean discoveryServer = "discovery".equals(name);
        var runtime = ExampleSupport.appRookConfig();
        runtime.setCachePersistenceDirectory(args[4]);
        var app = new EventBusApplication(name, runtime) {
            @Override
            public void initAttributes(Map<String, Object> attributes) {
                super.initAttributes(attributes);
                attributes.put(STORE_ATTRIBUTE, discoveryServer ? "discovery" : "store");
            }
        };
        var communication = new CommunicationSpiConfig(SocketAddress.inetSocketAddress(Integer.parseInt(args[3]), HOST));
        communication.getServerConfig().setWorkerThreads(1);
        var discovery = new DiscoveryConfig().setDiscoveryType(DiscoveryType.HTTP);
        if (discoveryServer) {
            var listener = new HttpDiscoveryServerConfig().setHost(HOST).setPort(Integer.parseInt(args[2])).setRootPath("/dsc");
            listener.setWorkerThreads(1);
            discovery.setHttpDiscoveryServerConfig(listener);
        } else {
            discovery.setDiscoveryServerAddress("http://" + HOST + ":" + args[2] + "/dsc/");
        }
        app.setClusterConfig(new ClusterConfig(args[1]).setDiscoverySpiConfig(discovery).setCommunicationSpiConfig(communication));

        try (AutoCloseable stopLoops = () -> ExampleSupport.shutdown(app);
                AutoCloseable stopNode = () -> stop(app)) {
            ExampleSupport.deploy(app);
            emit(new JsonObject().put("id", app.id()).put("durableId", app.getCacheReplicationIdentity()));
            try (var commands = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = commands.readLine()) != null) {
                    emit(command(app, new JsonObject(line)));
                }
            }
        }
    }

    private JsonObject command(EventBusApplication app, JsonObject request) throws Exception {
        var cache = (Cache<String>) app.caching().<String>getCache(CACHE);
        switch (request.getString("op")) {
            case "create" -> {
                var config = new CacheConfig<String>(CACHE).setCacheGroup(CacheGroup.attribute(STORE_ATTRIBUTE, "store"));
                config.setValueType(String.class);
                var created = Promise.<Cache<String>>promise();
                app.caching().createOrGetCache(config, created::complete);
                ExampleSupport.await(created.future());
            }
            case "watch" -> cache.addEntryUpdateListeners((event, key, before, after) -> {
                if (KEY.equals(key)) {
                    events.add(after);
                }
            });
            case "interrupt-replication" -> interruptReplication(app);
            case "enqueue" -> {
                // Each future also waits for the isolated replica's receipt. Observe the outbox
                // and the backup's value separately before crashing this process.
                var pending = cache.put(KEY, request.getString("value"));
                if (pending.failed()) {
                    ExampleSupport.await(pending);
                }
            }
            case "write" -> {
                try {
                    return new JsonObject().put("written", ExampleSupport.await(cache.put(KEY, request.getString("value"))));
                } catch (ExecutionException failure) {
                    return new JsonObject().put("rejected", failure.getCause().getMessage());
                }
            }
            case "state" -> {
                var state = new JsonObject().put("exists", cache != null);
                if (cache != null) {
                    var pendingTargets = cache.getRemoteQueue().values().stream()
                            .map(CacheRemoteQueueEntry::getTargetNodeId).toList();
                    state.put("primary", cache.getPrimaryNodeId()).put("term", cache.getPrimaryTerm())
                            .put("ready", cache.isPrimaryReady()).put("pending", pendingTargets.size())
                            .put("pendingTargets", new JsonArray(pendingTargets))
                            .put("intercepted", intercepted.get()).put("value", cache.get(KEY))
                            .put("events", new JsonArray(events));
                }
                return state;
            }
            default -> throw new IllegalArgumentException("Unknown operation " + request.getString("op"));
        }
        return new JsonObject();
    }

    private void interruptReplication(EventBusApplication app) throws Exception {
        var path = app.cluster().getNodes().values().stream()
                .filter(node -> "replica".equals(node.getName()))
                .map(ClusterNode::getComSocket).filter(Objects::nonNull).filter(TCPMessageSocket::isActive)
                .findFirst().orElseThrow(() -> new IOException("No active cluster socket to the replica"));
        // Only the former primary's outbound connection to this replica is affected.
        // Keeping the TCP connection open retains the replica in cluster membership.
        path.eventLoop().submit(() -> path.pipeline().addLast(new ChannelOutboundHandlerAdapter() {
            @Override
            public void write(ChannelHandlerContext context, Object message, ChannelPromise promise) {
                intercepted.incrementAndGet();
                ReferenceCountUtil.release(message);
                promise.tryFailure(new IOException("Example interrupted the primary-to-replica connection"));
            }
        })).get(5, TimeUnit.SECONDS);
    }

    private static void stop(EventBusApplication app) throws Exception {
        if (app.cluster() == null) {
            return;
        }
        try {
            if (app.cluster().getDiscoverySpi() instanceof HttpDiscoveryV2 discovery && discovery.getHttpServer() != null) {
                ExampleSupport.await(discovery.getHttpServer().stopGracefully());
            }
        } finally {
            ExampleSupport.<Void>await(app::stopApplication);
        }
    }

    private static void emit(JsonObject report) {
        System.out.println(REPORT + report.encode());
    }
}
