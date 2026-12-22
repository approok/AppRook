package example.webapi;

import com.approok.core.app.AppRookConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.json.JsonObject;
import com.approok.web.HttpUtil;
import com.approok.web.app.RestAPIApplication;
import com.approok.web.config.HttpServerConfig;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

public final class GreetingServer extends RestAPIApplication {
    private static final String ROUTE = "/greetings";

    GreetingServer() {
        super("greeting-service", localConfig());
        setClusterConfig(new ClusterConfig("local"));
        setClustered(false);
        var endpoint = HttpServerConfig.of("127.0.0.1", 0, "/");
        endpoint.setWorkerThreads(1);
        setEndPointConfig(endpoint);
    }

    private static AppRookConfig localConfig() {
        var config = AppRookConfig.defaultConfig();
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        return config;
    }

    @Override
    protected void configureRoutes() throws IOException {
        super.configureRoutes();
        getRouter().route(HttpMethod.GET, ROUTE).handler(ctx -> {
            String name = ctx.request().getParam("name");
            if (name == null || name.isBlank()) {
                HttpUtil.endResponse(ctx.response(), HttpResponseStatus.BAD_REQUEST,
                        new JsonObject().put("error", "A name is required"));
                return;
            }
            HttpUtil.endResponse(ctx.response(), HttpResponseStatus.OK,
                    new JsonObject().put("message", "Hello, " + name + "!"));
        });
    }

    public static void main(String[] args) throws Exception {
        var server = new GreetingServer();
        try {
            server.startLocal();
            System.out.println("http://127.0.0.1:" + server.getEndPointConfig().getPort() + ROUTE + "?name=Ada");
            System.out.println("Press Enter to stop.");
            System.in.read();
        } finally {
            server.stopLocal();
        }
    }

    void startLocal() throws Exception {
        var ready = new CompletableFuture<AsyncResult<GreetingServer>>();
        this.<GreetingServer>deploy(ready::complete);
        awaitSuccess(ready);
    }

    void stopLocal() throws Exception {
        try {
            var stopped = new CompletableFuture<AsyncResult<Void>>();
            stopApplication(stopped::complete);
            awaitSuccess(stopped);
        } finally {
            var contexts = getContextEventLoopGroup().shutdownGracefully(0, 10, TimeUnit.SECONDS);
            var workers = getWorkerEventLoopGroup().shutdownGracefully(0, 10, TimeUnit.SECONDS);
            contexts.get(10, TimeUnit.SECONDS);
            workers.get(10, TimeUnit.SECONDS);
        }
    }

    private static void awaitSuccess(CompletableFuture<? extends AsyncResult<?>> operation) throws Exception {
        var result = operation.get(10, TimeUnit.SECONDS);
        if (result.failed()) throw new IllegalStateException(result.cause());
    }
}
