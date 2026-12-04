package com.approok.examples.web;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.type.AuthType;
import com.approok.examples.support.ExampleSupport;
import com.approok.examples.support.LoopbackTls;
import com.approok.security.BasicAuthProvider;
import com.approok.security.user.AbstractUser;
import com.approok.security.user.User;
import com.approok.web.app.RestAPIApplication;
import com.approok.web.config.HttpServerConfig;
import com.approok.web.config.HttpWebSocketConfig;

/** Sends a WebSocket text frame to an AppRook EventBus consumer and reads its quote reply. */
public final class WebSocketEventBusExample {

    private static final String HOST = "127.0.0.1";
    private static final String PATH = "/ws";
    private static final String TOPIC = "example.invoice.quote";

    private WebSocketEventBusExample() {
    }

    /**
     * Opens an authenticated WebSocket over verified TLS and checks its EventBus round trip.
     *
     * @param args unused command-line arguments
     * @throws Exception if the upgrade, request, reply or shutdown fails
     */
    public static void main(String[] args) throws Exception {
        var app = new RestAPIApplication("websocket-example", ExampleSupport.runtimeConfig());
        String password = UUID.randomUUID().toString();
        try (var tls = LoopbackTls.create(); AutoCloseable stopContext = () -> ExampleSupport.shutdown(app)) {
            var config = HttpServerConfig.of(HOST, 0, "/");
            config.setWorkerThreads(1);
            config.setSsl(true);
            config.setSslConfiguration(tls.serverConfig());
            config.getHttpSecurityConfig().setAuthType(AuthType.BASIC);
            config.setWebSocketEnabled(true);
            var upgrade = new HttpWebSocketConfig();
            upgrade.setWebSocketPath(PATH);
            upgrade.setPermissions(List.of("role:QUOTE_READER"));
            config.setWebSocketConfig(upgrade);
            app.setEndPointConfig(config);
            app.setBasicAuthProvider(new QuoteAuth(password));
            ExampleSupport.deploy(app);

            try (AutoCloseable stopServer = () -> ExampleSupport.await(app.webServer().stopGracefully())) {
                app.webServer().getWebSocketManager().createWebSocketConsumer(TOPIC, request -> {
                    int quantity = request.getBodyAsJsonObject().getInteger("quantity");
                    request.replySuccess(new JsonObject().put("totalCents", 500 * quantity));
                });
                exchange(config.getPort(), tls, password);
            }
        }
    }

    private static void exchange(int port, LoopbackTls tls, String password) throws Exception {
        var received = new CompletableFuture<String>();
        var listener = new QuoteListener(received);
        String basic = Base64.getEncoder().encodeToString(("quote-reader:" + password).getBytes(StandardCharsets.UTF_8));
        try (var client = HttpClient.newBuilder().sslContext(tls.clientContext())
                .proxy(HttpClient.Builder.NO_PROXY)
                .connectTimeout(Duration.ofSeconds(5)).build()) {
            var socket = client.newWebSocketBuilder()
                    .header("Authorization", "Basic " + basic)
                    .buildAsync(URI.create("wss://" + HOST + ":" + port + PATH), listener).get(5, TimeUnit.SECONDS);
            try {
                var request = new JsonObject().put("action", "REQUEST").put("topic", TOPIC)
                        .put("body", new JsonObject().put("quantity", 3));
                socket.sendText(request.encode(), true).get(5, TimeUnit.SECONDS);
                var reply = new JsonObject(received.get(5, TimeUnit.SECONDS));
                if (reply.getInteger("totalCents", 0) != 1500) {
                    throw new IllegalStateException("The EventBus quote should be 1500 cents");
                }
                socket.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(5, TimeUnit.SECONDS);
            } finally {
                socket.abort();
            }
        }
        System.out.println("WebSocket EventBus reply verified: 1500 cents");
    }

    private static final class QuoteAuth extends BasicAuthProvider {
        private final String password;
        private final User user;

        private QuoteAuth(String password) {
            this.password = password;
            var quoteReader = new AbstractUser() { };
            quoteReader.setPermissions(new JsonArray().add(new JsonObject().put("type", "role").put("value", "QUOTE_READER")));
            user = quoteReader;
        }

        @Override
        public void authenticate(String username, String candidate, Handler<AsyncResult<User>> reply) {
            reply.handle("quote-reader".equals(username) && password.equals(candidate)
                    ? Future.succeededFuture(user) : Future.failedFuture("Invalid quote reader"));
        }
    }

    private static final class QuoteListener implements WebSocket.Listener {
        private final CompletableFuture<String> received;
        private final StringBuilder message = new StringBuilder();

        private QuoteListener(CompletableFuture<String> received) {
            this.received = received;
        }

        @Override
        public CompletionStage<?> onText(WebSocket socket, CharSequence text, boolean last) {
            message.append(text);
            if (last) {
                received.complete(message.toString());
            }
            socket.request(1);
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public void onError(WebSocket socket, Throwable failure) {
            received.completeExceptionally(failure);
        }
    }
}
