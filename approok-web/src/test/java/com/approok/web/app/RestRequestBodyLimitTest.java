package com.approok.web.app;

import com.approok.web.HttpUtil;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RestRequestBodyLimitTest {
    private static final int FIVE_MIB = 5 * 1024 * 1024;

    @Test
    void defaultLimitAcceptsFiveMiBAndRejectsOneMoreByteBeforeDispatch() throws Exception {
        try (var fixture = new RoutingTestSupport(); var client = client()) {
            var app = fixture.listeningRest("/store");
            var calls = register(app, "/orders");
            post(client, app, "/orders", json(FIVE_MIB), 200);
            post(client, app, "/orders", json(FIVE_MIB + 1), 413);
            assertEquals(1, calls.get());
        }
    }

    @Test
    void configuredLimitAppliesToBothRoutesAndResetsBetweenRequests() throws Exception {
        try (var fixture = new RoutingTestSupport(); var client = client()) {
            var app = fixture.rest("/store");
            app.getEndPointConfig().setMaxBodySize(1024);
            RoutingTestSupport.listen(app);
            var orders = register(app, "/orders");
            var inventory = register(app, "/inventory");
            post(client, app, "/orders", json(1024), 200);
            post(client, app, "/inventory", json(1024), 200);
            post(client, app, "/orders", json(1025), 413);
            post(client, app, "/inventory", json(1025), 413);
            post(client, app, "/orders", json(128), 200);
            assertEquals(2, orders.get());
            assertEquals(1, inventory.get());
        }
    }

    @Test
    void countsUtf8BytesAcrossChunksWithoutAContentLength() throws Exception {
        try (var fixture = new RoutingTestSupport(); var client = client()) {
            var app = fixture.rest("/store");
            byte[] prefix = "{\"item\":\"".getBytes(StandardCharsets.UTF_8);
            byte[] exact = "çay\"}".getBytes(StandardCharsets.UTF_8);
            byte[] larger = "çay!\"}".getBytes(StandardCharsets.UTF_8);
            app.getEndPointConfig().setMaxBodySize(prefix.length + exact.length);
            RoutingTestSupport.listen(app);
            var orders = register(app, "/orders");
            post(client, app, "/orders", HttpRequest.BodyPublishers.ofByteArrays(List.of(prefix, exact)), 200);
            post(client, app, "/orders", HttpRequest.BodyPublishers.ofByteArrays(List.of(prefix, larger)), 413);
            assertEquals(1, orders.get());
        }
    }

    @Test
    void lateMultipartRejectionPreservesAcceptedUploadsAndUnrelatedFiles(@TempDir Path uploads) throws Exception {
        var existing = Files.writeString(uploads.resolve("keep.txt"), "unrelated");
        // Complete both a small part and a disk-backed part before the final field crosses the limit.
        var small = "notebook";
        var large = "sample".repeat(4096);
        var parts = ("--orders\r\nContent-Disposition: form-data; name=\"item\"; filename=\"item.txt\"\r\n\r\n"
                + small + "\r\n--orders\r\nContent-Disposition: form-data; name=\"list\"; filename=\"list.txt\"\r\n\r\n"
                + large + "\r\n--orders\r\nContent-Disposition: form-data; name=\"note\"\r\n\r\n")
                .getBytes(StandardCharsets.UTF_8);
        var end = "ok\r\n--orders--\r\n".getBytes(StandardCharsets.UTF_8);
        var over = "ok!\r\n--orders--\r\n".getBytes(StandardCharsets.UTF_8);
        try (var fixture = new RoutingTestSupport(); var client = client()) {
            var app = fixture.rest("/store");
            app.getEndPointConfig().setDefaultFileUploadDir(uploads).setMaxBodySize(parts.length + end.length);
            RoutingTestSupport.listen(app);
            var calls = new AtomicInteger();
            app.getRouter().route(HttpMethod.POST, "/upload").handler(ctx -> {
                calls.incrementAndGet();
                HttpUtil.endResponse(ctx.response(), HttpResponseStatus.OK, ctx.getRequestBodyAsFormData().get("note").toString());
            });
            var uri = URI.create("http://127.0.0.1:" + app.getEndPointConfig().getPort() + "/store/upload");
            var accepted = upload(client, uri, parts, end);
            assertEquals(200, accepted.statusCode());
            assertEquals("ok", accepted.body());
            var saved = filesIn(uploads);
            assertEquals(3, saved.size());
            var first = saved.stream().filter(path -> !path.equals(existing)).toList();
            var contents = List.of(Files.readString(first.get(0)), Files.readString(first.get(1)));
            assertEquals(List.of(small, large), contents.stream().sorted().toList());

            assertEquals(413, upload(client, uri, parts, over).statusCode());
            assertEquals(1, calls.get());
            assertEquals(saved, filesIn(uploads));
            assertEquals("unrelated", Files.readString(existing));
            assertEquals(contents, List.of(Files.readString(first.get(0)), Files.readString(first.get(1))));
        }
    }

    private static List<Path> filesIn(Path uploads) throws Exception {
        try (var files = Files.list(uploads)) {
            return files.sorted().toList();
        }
    }

    private static HttpResponse<String> upload(HttpClient client, URI uri, byte[] parts, byte[] end) throws Exception {
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(15))
                .header("Content-Type", "multipart/form-data; boundary=orders")
                .POST(HttpRequest.BodyPublishers.ofByteArrays(List.of(parts, end))).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static HttpClient client() {
        return HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
                .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build();
    }

    private static AtomicInteger register(RestAPIApplication app, String path) {
        var calls = new AtomicInteger();
        app.getRouter().route(HttpMethod.POST, path).handler(ctx -> {
            calls.incrementAndGet();
            HttpUtil.endResponse(ctx.response(), HttpResponseStatus.OK, Integer.toString(ctx.getBody().length()));
        });
        return calls;
    }

    private static HttpRequest.BodyPublisher json(int size) {
        String envelope = "{\"note\":\"\"}";
        return HttpRequest.BodyPublishers.ofString("{\"note\":\"" + "a".repeat(size - envelope.length()) + "\"}");
    }

    private static void post(HttpClient client, RestAPIApplication app, String path,
            HttpRequest.BodyPublisher body, int status) throws Exception {
        var uri = URI.create("http://127.0.0.1:" + app.getEndPointConfig().getPort() + "/store" + path);
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json").POST(body).build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(status, response.statusCode(), path);
        if (status == 200 && body.contentLength() >= 0) assertEquals(Long.toString(body.contentLength()), response.body());
    }
}
