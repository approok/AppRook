package com.approok.web.app;

import java.util.*;
import java.util.concurrent.*;
import com.approok.core.app.AppRookConfig;
import com.approok.core.cluster.*;
import com.approok.core.json.JsonObject;
import com.approok.core.log.Logger;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.core.type.NodeType;
import com.approok.web.config.HttpServerConfig;
import com.approok.web.http.*;
import com.approok.web.http.route.*;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpScheme;
import io.netty.handler.codec.http.HttpVersion;

public class RoutingTestSupport implements AutoCloseable {
    public final List<AbstractWebApplication> applications = new ArrayList<>();
    private final List<ActiveSocket> sockets = new ArrayList<>();

    public static AppRookConfig config() {
        AppRookConfig config = AppRookConfig.defaultConfig(); config.setCachePersistenceDirectory(null);
        config.setContextThreadCount(1); config.setWorkerThreadCount(1);
        return config;
    }
    public <T extends AbstractWebApplication> T prepare(T app, String root) {
        applications.add(app); app.logger(Logger.create());
        app.setAttributes(new HashMap<>());
        HttpServerConfig config = new HttpServerConfig();
        config.setHost("127.0.0.1"); config.setPort(0); config.setRootPath(root); config.setWorkerThreads(1);
        app.setEndPointConfig(config); app.initAttributes(app.getAttributes());
        return app;
    }
    public RestAPIApplication rest(String root) {
        RestAPIApplication app = prepare(new RestAPIApplication("rest", config()), root);
        app.setRouter(new HttpRouter(app)); return app;
    }
    public GatewayApplication gateway() {
        GatewayApplication gateway = prepare(new GatewayApplication("gateway", config()), "/api");
        Cluster cluster = new Cluster(); cluster.setNodes(new ConcurrentHashMap<>()); cluster.setContext(gateway);
        gateway.cluster(cluster); return gateway;
    }
    public RestAPIApplication listeningRest(String root) throws Exception {
        RestAPIApplication rest = prepare(new RestAPIApplication("rest", config()), root);
        listen(rest); return rest;
    }
    public static void listen(AbstractWebApplication app) throws Exception {
        CompletableFuture<Void> ready = new CompletableFuture<>();
        app.initEndPoint(result -> {
            if (result.succeeded()) ready.complete(null); else ready.completeExceptionally(result.cause());
        });
        ready.get(4, TimeUnit.SECONDS);
    }
    public static class ActiveSocket extends TCPMessageSocket {
        public boolean active = true;
        @Override public boolean isActive() { return active; }
    }
    public ActiveSocket connection() {
        ActiveSocket socket = new ActiveSocket(); sockets.add(socket); return socket;
    }
    public ClusterNode node(String id, String root, int port) {
        ClusterNode node = new ClusterNode(); node.setId(id); node.setName(id); node.setNodeType(NodeType.RestAPIApp);
        node.setAttributes(new HashMap<>(Map.of("hasHttpEndPoint", true, "endPointConfiguration",
                new JsonObject().put("rootPath", root).put("host", "127.0.0.1").put("port", port).put("ssl", false).encode())));
        node.setComSocket(connection()); return node;
    }
    public HttpRouteCatalog catalog(ClusterNode node, long revision, boolean ready, HttpRouteDescriptor... routes) {
        return new HttpRouteCatalog(node.id(), "boot-" + node.id(), revision, ready,
                HttpRouteMatcher.path(node.getParsedEndPointConfig().getString("rootPath")),
                new HttpEndpoint(HttpScheme.HTTP, "127.0.0.1", node.getParsedEndPointConfig().getInteger("port")), List.of(routes));
    }
    public static HttpRouteDescriptor route(String method, String path) { return new HttpRouteDescriptor(method, path, false); }
    public ClusterNode advertise(GatewayApplication gateway, String id, int port, HttpRouteDescriptor... routes) {
        ClusterNode node = node(id, "/shop", port); gateway.cluster().getNodes().put(node.id(), node);
        gateway.getRouteTable().update(node, node.getComSocket(), catalog(node, 1, true, routes)); return node;
    }
    public static HttpRequest request(String method, String path) {
        return new HttpRequest(HttpVersion.HTTP_1_1, HttpMethod.valueOf(method), path, true);
    }
    @Override public void close() throws Exception {
        for (AbstractWebApplication app : applications) {
            app.beforeHttpServerStop();
            if (app.webServer() != null) {
                app.webServer().stop();
                app.webServer().getWorkerGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
            }
            if (app instanceof RestAPIApplication rest) rest.closeRoutePublisher();
            app.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
            app.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
        }
        for (ActiveSocket socket : sockets) socket.unsafe().closeForcibly();
    }
}
