package examples;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import com.approok.core.Context;
import com.approok.core.app.AppRookConfig;
import com.approok.core.log.Logger;
import com.approok.web.config.HttpClientConfig;
import com.approok.web.http.HttpHeaderValues;
import com.approok.web.http.client.HttpClient;
import com.approok.web.http.client.HttpClientRequest;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/** Exercises query parameters, form fields and multipart uploads against a disposable local HTTP service. */
public class TestDK {

    private static final String HOST = "127.0.0.1";
    private static final String PATH = "/items";

    /**
     * Starts the fixture on a free port and verifies the requests with synthetic data.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        try {
            run();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("The HTTP example was interrupted", interrupted);
        } catch (Exception failure) {
            throw new IllegalStateException("The local HTTP example failed", failure);
        }
    }

    private static void run() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(HOST, 0), 0);
        try {
            server.createContext(PATH, TestDK::handleRequest);
            server.start();
            int port = server.getAddress().getPort();

            var runtime = AppRookConfig.defaultConfig();
            runtime.setContextThreadCount(1);
            runtime.setWorkerThreadCount(1);
            var context = new Context(runtime) { };
            context.logger(Logger.create());
            var settings = new HttpClientConfig();
            settings.setConnectTimeout(3_000);
            settings.setResponseTimeout(5_000);
            var client = new HttpClient(context, settings, context.getWorkerEventLoopGroup());
            try {
                var query = client.get(port, HOST, PATH);
                query.params().put("item", "sample");
                verify(query);

                var form = client.post(port, HOST, PATH);
                form.setContentType(HttpHeaderValues.APPLICATION_X_WWW_FORM_URLENCODED);
                form.addBodyAttributes("item", "sample");
                verify(form);
                verifyUpload(client, port);
            } finally {
                client.close();
                var workers = context.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS);
                var eventLoop = context.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS);
                workers.syncUninterruptibly();
                eventLoop.syncUninterruptibly();
            }
        } finally {
            server.stop(0);
        }
        System.out.println("Local query, form and multipart requests verified.");
    }

    private static void verifyUpload(HttpClient client, int port) throws Exception {
        var file = Files.createTempFile("approok-upload-", ".txt");
        try {
            Files.writeString(file, "synthetic upload payload");
            var upload = client.post(port, HOST, PATH);
            upload.setContentType(HttpHeaderValues.MULTIPART_FORM_DATA);
            upload.addUploadFile("file", file.toFile());
            verify(upload);
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private static void handleRequest(HttpExchange exchange) throws IOException {
        try (exchange) {
            boolean valid = switch (exchange.getRequestMethod()) {
                case "GET" -> "item=sample".equals(exchange.getRequestURI().getRawQuery());
                case "POST" -> matchesForm(exchange);
                default -> false;
            };
            exchange.sendResponseHeaders(valid ? 204 : 400, -1);
        }
    }

    private static boolean matchesForm(HttpExchange exchange) throws IOException {
        String type = exchange.getRequestHeaders().getFirst("Content-Type");
        String body = new String(exchange.getRequestBody().readNBytes(8192), StandardCharsets.UTF_8);
        if (type != null && type.startsWith("multipart/form-data;")) {
            return body.contains("name=\"file\"") && body.contains("synthetic upload payload");
        }
        return "application/x-www-form-urlencoded".equals(type) && "item=sample".equals(body);
    }

    private static void verify(HttpClientRequest request) throws Exception {
        var status = new CompletableFuture<Integer>();
        request.go().onComplete(reply -> {
            if (reply.succeeded()) {
                status.complete(reply.result().status().code());
            } else {
                status.completeExceptionally(reply.cause());
            }
        });
        int code = status.get(8, TimeUnit.SECONDS);
        if (code != 204) {
            throw new IOException(request.method() + " returned HTTP " + code);
        }
    }
}
