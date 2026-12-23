package com.approok.web.app;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.management.ManagementFactory;
import java.util.*;
import java.util.concurrent.*;
import com.approok.core.app.*;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.eventbus.EventBusConfig;
import com.approok.core.json.*;
import com.approok.core.log.Logger;
import com.approok.core.security.AccessEntry;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.type.DiscoveryType;
import com.approok.web.config.*;
import com.approok.web.http.route.GatewayRouteTable;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;

/** A separate JVM running production discovery, event bus, router and proxy code. */
public final class ClusterProcessNode {
    public static void main(String[] args) throws Exception {
        String role = args[0], name = args[1], clusterName = args[2];
        int discoveryPort = Integer.parseInt(args[3]), communicationPort = Integer.parseInt(args[4]), httpPort = Integer.parseInt(args[5]);
        AppRookConfig threads = AppRookConfig.defaultConfig();
        threads.setSecurityProfile(com.approok.core.app.SecurityProfile.DEVELOPMENT);
        threads.setCachePersistenceDirectory(java.nio.file.Path.of("target", "cluster-cache", clusterName).toAbsolutePath().toString());
        threads.setContextThreadCount(2); threads.setWorkerThreadCount(2);
        AppRookApplication app = switch (role) {
            case "discovery" -> new EventBusApplication(name, threads);
            case "gateway" -> new GatewayApplication(name, threads);
            default -> new RestAPIApplication(name, threads);
        };
        app.logger(Logger.create().addConsoleOutputProvider());
        ClusterConfig cluster = new ClusterConfig(clusterName);
        CommunicationSpiConfig communication = new CommunicationSpiConfig(SocketAddress.inetSocketAddress(communicationPort, "127.0.0.1"));
        communication.setConnectTimeout(1000); communication.setMessageResponseTimeout(2000);
        communication.getServerConfig().setWorkerThreads(2);
        cluster.setCommunicationSpiConfig(communication);
        DiscoveryConfig discovery = new DiscoveryConfig().setDiscoveryType(DiscoveryType.HTTP);
        if (role.equals("discovery")) {
            HttpDiscoveryServerConfig server = new HttpDiscoveryServerConfig().setHost("127.0.0.1").setPort(discoveryPort).setRootPath("/dsc");
            server.setWorkerThreads(2); discovery.setHttpDiscoveryServerConfig(server);
        } else discovery.setDiscoveryServerAddress("http://127.0.0.1:" + discoveryPort + "/dsc/");
        cluster.setDiscoverySpiConfig(discovery); app.setClusterConfig(cluster);
        app.setEventBusConfig(new EventBusConfig().withAccessEntry(AccessEntry.any()));
        if (app instanceof AbstractWebApplication web) {
            HttpServerConfig server = new HttpServerConfig().setHost("127.0.0.1").setPort(httpPort)
                    .setRootPath(role.equals("gateway") ? "/api" : "/shop");
            server.setWorkerThreads(2); web.setEndPointConfig(server);
        }
        if (app instanceof GatewayApplication gateway) {
            HttpClientConfig client = new HttpClientConfig().setMaxConnectionsPerEndpoint(16).setMaxTotalConnections(32)
                    .setMaxPendingAcquires(128).setMaxPendingAcquiresPerEndpoint(64).setAcquireTimeout(2000)
                    .setRequestTimeout(4000).setResponseBodyTimeout(2000);
            client.setMaxPoolSizePerEndpoint(16); client.setIdleSocketTimeout(1000);
            GatewayConfig config = GatewayConfig.getDefault(); config.setProxyClientConfig(client); gateway.setGatewayConfig(config);
        }
        CompletableFuture<Void> ready = new CompletableFuture<>();
        app.deploy(result -> {
            if (result.failed()) ready.completeExceptionally(result.cause()); else ready.complete(null);
        });
        ready.get(30, TimeUnit.SECONDS);
        if (app instanceof RestAPIApplication rest) {
            add(rest, "GET", "/common");
            add(rest, role.equals("orders") ? "GET" : "POST", "/orders");
            if (role.equals("payments")) add(rest, "GET", "/payments");
        }
        emit(new JsonObject().put("ready", true).put("nodeId", app.id()).put("pid", ProcessHandle.current().pid()));
        Map<String, List<Object>> cacheEvents = new java.util.concurrent.ConcurrentHashMap<>();
        try (BufferedReader input = new BufferedReader(new InputStreamReader(System.in, java.nio.charset.StandardCharsets.UTF_8))) {
            String line;
            while ((line = input.readLine()) != null) {
                JsonObject command = new JsonObject(line), response = new JsonObject().put("id", command.getString("id"));
                try {
                    switch (command.getString("op")) {
                        case "cacheCreate" -> {
                            CompletableFuture<com.approok.cache.Cache<Object>> created = new CompletableFuture<>();
                            app.caching().createOrGetCache(new com.approok.cache.CacheConfig<Object>(command.getString("cache")), created::complete);
                            created.get(6, TimeUnit.SECONDS);
                        }
                        case "cachePause" -> {
                            var getter = com.approok.cache.Caching.class.getDeclaredMethod("replicationQueue"); getter.setAccessible(true);
                            Object manager = getter.invoke(app.caching());
                            var pause = manager.getClass().getDeclaredMethod("pause", com.approok.cache.CacheWrapper.class, String.class, boolean.class);
                            pause.setAccessible(true);
                            var target = app.cluster().getNodes().values().stream().filter(node -> command.getString("target").equals(node.getName())).findFirst().orElseThrow();
                            pause.invoke(manager, app.caching().getCache(command.getString("cache")), target.id(), true);
                        }
                        case "cacheWatch" -> {
                            var cache = (com.approok.cache.Cache<Object>) app.caching().getCache(command.getString("cache"));
                            List<Object> events = new java.util.concurrent.CopyOnWriteArrayList<>(); cacheEvents.put(command.getString("cache"), events);
                            cache.addEntryUpdateListeners((event, key, before, after) -> events.add(after));
                        }
                        case "cacheEnqueue", "cachePut" -> {
                            var cache = (com.approok.cache.Cache<Object>) app.caching().getCache(command.getString("cache"));
                            com.approok.core.async.Future<?> operation = Boolean.TRUE.equals(command.getBoolean("remove"))
                                    ? cache.remove(com.approok.cache.query.expr.CacheQuery.all()) : cache.put("k", command.getString("value"));
                            if (command.getString("op").equals("cachePut") && !operation.failed()) com.approok.web.http.ProxyTestSupport.result(operation);
                            response.put("failed", operation.failed());
                            if (operation.failed()) response.put("failure", operation.cause().toString());
                        }
                        case "cacheState" -> {
                            var cache = (com.approok.cache.Cache<Object>) app.caching().getCache(command.getString("cache"));
                            response.put("exists", cache != null);
                            if (cache != null) response.put("primary", cache.getPrimaryNodeId()).put("local", app.id())
                                    .put("ready", cache.isPrimaryReady()).put("term", cache.getPrimaryTerm())
                                    .put("pending", cache.getRemoteQueue().size()).put("value", cache.get("k"))
                                    .put("events", new JsonArray(cacheEvents.getOrDefault(command.getString("cache"), List.of())));
                        }
                        case "add" -> add((RestAPIApplication) app, command.getString("method"), command.getString("path"));
                        case "remove" -> com.approok.web.http.ProxyTestSupport.result(((RestAPIApplication) app).getRouter()
                                .removeRouteAsync(command.getString("method") + " " + command.getString("path")));
                        case "candidates" -> {
                            try {
                                var found = ((GatewayApplication) app).getRouteTable().candidates(command.getString("method"), command.getString("path"), Set.of());
                                JsonArray names = new JsonArray(); found.forEach(c -> names.add(c.node().getName())); response.put("names", names);
                            } catch (com.approok.web.http.HttpProxyRoutingException unavailable) { response.put("status", unavailable.status().code()); }
                        }
                        case "disconnect" -> app.cluster().getNodes().values().stream().filter(n -> !n.id().equals(app.id()))
                                .forEach(n -> { if (n.getComSocket() != null) n.getComSocket().close(); });
                        case "stats" -> {
                            if (Boolean.TRUE.equals(command.getBoolean("gc"))) System.gc();
                            response.put("heap", ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed())
                                    .put("threads", ManagementFactory.getThreadMXBean().getThreadCount())
                                    .put("nodes", app.cluster().getNodes().size())
                                    .put("gcMillis", ManagementFactory.getGarbageCollectorMXBeans().stream().mapToLong(b -> Math.max(0, b.getCollectionTime())).sum());
                            JsonObject connections = new JsonObject();
                            app.cluster().getNodes().values().forEach(n -> {
                                if (n.getComSocket() != null && n.getComSocket().isActive()) connections.put(n.getName(), n.getComSocket().id().asLongText());
                            });
                            response.put("clusterConnections", connections);
                            JsonObject identities = new JsonObject();
                            app.cluster().getNodes().values().forEach(n -> {
                                if (n.getCacheReplicationIdentity() != null) identities.put(n.getName(), n.getCacheReplicationIdentity());
                            });
                            response.put("cacheIdentities", identities);
                            if (app instanceof GatewayApplication gateway) {
                                JsonArray pools = new JsonArray();
                                for (var pool : gateway.webServer().getProxyClient().endpointSnapshots())
                                    pools.add(new JsonObject().put("endpoint", pool.endpointKey).put("connections", pool.connections)
                                            .put("idle", pool.idle).put("pending", pool.pending).put("waiters", pool.waiters)
                                            .put("created", pool.created).put("hits", pool.hits));
                                response.put("pools", pools);
                            }
                        }
                        case "exit" -> { emit(response.put("ok", true)); System.exit(0); }
                        default -> throw new IllegalArgumentException("Unknown test command");
                    }
                    emit(response.put("ok", true));
                } catch (Throwable failure) { emit(response.put("error", failure.toString())); }
            }
        }
        System.exit(0);
    }

    private static void add(RestAPIApplication rest, String method, String path) throws Exception {
        var route = rest.getRouter().route(method + " " + path, path, HttpMethod.valueOf(method));
        route.handler(ctx ->
                com.approok.web.HttpUtil.endResponse(ctx.response(), HttpResponseStatus.OK, rest.getName() + "|" + ctx.request().method() + "|" + ctx.request().uri()));
        com.approok.web.http.ProxyTestSupport.result(route.whenApplied());
    }
    private static void emit(JsonObject response) { System.out.println("HARNESS " + response.encode()); System.out.flush(); }
}
