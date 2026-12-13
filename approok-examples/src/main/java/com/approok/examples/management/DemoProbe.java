package com.approok.examples.management;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.time.Duration;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;

/** Verifies the live demo through the same public routes a developer uses. */
final class DemoProbe implements AutoCloseable {

    private static final Duration TIMEOUT = Duration.ofSeconds(4);
    private final int basePort;
    private final Path directory;
    private final HttpClient http;
    private final HttpClient https;

    DemoProbe(int basePort, Path directory) throws Exception {
        this.basePort = basePort;
        this.directory = directory;
        https = HttpClient.newBuilder().connectTimeout(TIMEOUT)
                .sslContext(trustCertificate(directory.resolve("management-cert.pem"))).build();
        http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    }

    void verify(boolean hasAdministrator) throws IOException, InterruptedException {
        waitForGateway();
        System.out.println("Gateway reached Orders and Inventory. Orders received a remote EventBus reply.");
        verifyAuth();
        System.out.println("Auth issued and verified a JWT for the demo user.");
        if (hasAdministrator) {
            verifySignInPage();
        } else {
            verifyFirstRunSetup();
            System.out.println("Management is ready for first-time administrator setup.");
        }
        verifyManagementAssets();
        send(https, request(secure("/mgt/nodes/workloads")).GET(), 401);
        send(https, request(secure("/mgt/nodes/workload-history")).GET(), 401);
        send(https, request(secure("/mgt/cluster/overview")).GET(), 401);
    }

    void pulse() throws IOException, InterruptedException {
        verifyGatewayService("orders");
        verifyGatewayService("inventory");
        verifyEventBus();
    }

    void verifyGatewayService(String name) throws IOException, InterruptedException {
        verifyService(http, local(1, "/api/" + name + "/status"), name);
    }

    void verifyEventBus() throws IOException, InterruptedException {
        JsonObject dispatched = read(http, local(1, "/api/orders/dispatch"), 200);
        require("orders".equals(dispatched.getString("service"))
                && "order-dispatched".equals(dispatched.getString("event"))
                && "eventbus".equals(dispatched.getString("processedBy")), "Orders did not receive the EventBus reply");
    }

    void verifyPerformanceSample(boolean fail) throws IOException, InterruptedException {
        verifyPerformanceSample(fail, false);
    }

    void verifyPerformanceSample(boolean fail, boolean secondary) throws IOException, InterruptedException {
        var result = read(http, local(1, "/api/orders/performance-lab?fail=" + fail + "&secondary=" + secondary), fail ? 503 : 200);
        require(fail ? "eventbus-unavailable".equals(result.getString("status")) : "eventbus".equals(result.getString("processedBy")),
                "The demo performance request did not reach the EventBus consumer");
    }

    private void waitForGateway() throws IOException, InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(25).toNanos();
        IOException last;
        do {
            try {
                pulse();
                return;
            } catch (IOException failure) {
                last = failure;
            }
            Thread.sleep(Duration.ofMillis(350));
        } while (System.nanoTime() < deadline);
        throw new IOException("Gateway routes or the EventBus consumer did not become ready", last);
    }

    private void verifyAuth() throws IOException, InterruptedException {
        String password = Files.readString(directory.resolve(DemoAuth.PASSWORD_FILE)).strip();
        JsonObject credentials = new JsonObject().put("userName", DemoAuth.USER_NAME).put("password", password);
        JsonObject login = post(local(2, DemoAuth.ROOT_PATH + "/login"), credentials);
        String token = login.getString("token");
        require("succeeded".equals(login.getString("status")) && token != null && !token.isBlank(),
                "Auth login did not issue a token");
        JsonObject verified = post(local(2, DemoAuth.ROOT_PATH + "/verifyToken"), new JsonObject().put("token", token));
        require("succeeded".equals(verified.getString("status")) && DemoAuth.USER_NAME.equals(verified.getString("userName")),
                "Auth did not verify the issued token");
    }

    private void verifyFirstRunSetup() throws IOException, InterruptedException {
        URI index = secure("/mgt/ui/");
        URI setupUri = secure("/mgt/ui/setup/");
        var redirect = https.send(request(index).GET().build(), HttpResponse.BodyHandlers.discarding());
        require(redirect.statusCode() == 303 && index.resolve(redirect.headers().firstValue("Location").orElse(""))
                .equals(setupUri), "Management did not direct the first visit to administrator setup");
        String setup = send(https, request(setupUri).GET(), 200);
        require(setup.contains("name=\"setupCode\"") && setup.contains("name=\"confirmPassword\""),
                "Management did not serve its first-time setup form");
        require(Files.isRegularFile(directory.resolve(DemoManagement.SETUP_CODE_FILE))
                && Files.notExists(directory.resolve(DemoManagement.USER_FILE)),
                "Management must wait for setup before creating the administrator file");
    }

    private void verifyManagementAssets() throws IOException, InterruptedException {
        String script = managementAsset("app.js", "text/javascript");
        require(script.contains("mountUi"), "Management UI did not serve its entry point");
        for (String asset : List.of("cache-views.js", "cluster-node-views.js", "detail-timeline-view.js", "http-server-views.js", "management-api.js",
                "management-dom.js", "management-view.js", "infrastructure-history-view.js", "node-timeline-view.js", "node-resource-history-view.js",
                "management-metrics.js", "management-theme.js", "node-presentation.js", "nodes-inventory.js",
                "overview-view.js", "performance-history-view.js", "queue-consumer-views.js", "stream-view.js", "tcp-server-views.js",
                "telemetry-health-view.js", "traffic-history-view.js", "traffic-view.js")) {
            managementAsset(asset, "text/javascript");
        }
        managementAsset("styles.css", "text/css");
        managementAsset("theme.css", "text/css");
        for (String font : List.of("inter-variable.woff2", "space-grotesk-latin-wght-normal.woff2",
                "space-grotesk-latin-ext-wght-normal.woff2", "space-mono-latin-400-normal.woff2",
                "space-mono-latin-ext-400-normal.woff2", "space-mono-latin-700-normal.woff2",
                "space-mono-latin-ext-700-normal.woff2")) {
            byte[] bytes = managementAssetBytes(font, "font/woff2");
            require(bytes.length > 4 && bytes[0] == 'w' && bytes[1] == 'O' && bytes[2] == 'F' && bytes[3] == '2',
                    "Invalid Management WOFF2 asset " + font);
        }
    }

    void verifyManagement(List<String> roles, String userName, String password) throws IOException, InterruptedException {
        verifySignInPage();
        send(https, request(secure("/mgt/cluster/overview")).GET(), 401);

        String credentials = userName + ":" + password;
        String basic = "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
        send(https, request(secure("/mgt/ui/session")).header("Authorization", basic)
                .POST(HttpRequest.BodyPublishers.noBody()), 204);
        send(https, request(secure("/mgt/cluster/overview")).header("Authorization", basic).GET(), 200);

        var response = new JsonObject(send(https, request(secure("/mgt/nodes/list"))
                .header("Authorization", basic).GET(), 200));
        var nodes = response.getJsonArray("nodes");
        var names = new HashSet<String>();
        if (nodes != null) {
            for (int index = 0; index < nodes.size(); index++) {
                names.add(nodes.getJsonObject(index).getString("name"));
            }
        }
        var expectedNames = roles.stream().map(role -> role.equals("management") ? DemoManagement.NODE_NAME : role)
                .collect(Collectors.toSet());
        require(names.equals(expectedNames), "Unexpected management node list: " + names);

        var topology = new JsonObject(send(https, request(secure("/mgt/cluster/topology"))
                .header("Authorization", basic).GET(), 200));
        require("clustered".equals(topology.getString("mode")) && topology.getJsonArray("nodes").size() == roles.size(),
                "Management did not report the full demo cluster topology");

        var health = new JsonObject(send(https, request(secure("/mgt/nodes/health"))
                .header("Authorization", basic).GET(), 200));
        require(!health.getBoolean("partial", true) && health.getJsonArray("nodes").size() == roles.size(),
                "Management could not confirm health for all demo nodes");

        verifyTcpListeners(basic, expectedNames);
        verifyHttpListeners(basic, expectedNames);
        verifyQueueJobs(basic);
        verifyConsumerTraffic(basic);
        verifyTelemetry(basic, nodes);
    }

    private void verifySignInPage() throws IOException, InterruptedException {
        String page = managementAsset("", "text/html");
        require(page.contains("<title>AppRook Management</title>"), "Management UI did not serve its index");
    }

    private String managementAsset(String name, String mimeType) throws IOException, InterruptedException {
        return new String(managementAssetBytes(name, mimeType), StandardCharsets.UTF_8);
    }

    private byte[] managementAssetBytes(String name, String mimeType) throws IOException, InterruptedException {
        URI uri = secure("/mgt/ui/" + name);
        var reply = https.send(request(uri).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        require(reply.statusCode() == 200, "Management UI asset " + uri.getPath() + " returned " + reply.statusCode());
        require(reply.body().length > 0, "Empty Management UI asset " + uri.getPath());
        String actual = reply.headers().firstValue("Content-Type").orElse("").split(";", 2)[0].strip();
        require(mimeType.equalsIgnoreCase(actual), "Unexpected Content-Type for " + uri.getPath() + ": " + actual);
        return reply.body();
    }

    private void verifyTcpListeners(String basic, Set<String> expectedNames)
            throws IOException, InterruptedException {
        var inventory = new JsonObject(send(https, request(secure("/mgt/tcp-servers/list"))
                .header("Authorization", basic).GET(), 200));
        var listeners = inventory.getJsonArray("servers").streamAsJsonObject()
                .filter(listener -> "cluster_communication".equals(listener.getString("kind"))
                        && "listening".equals(listener.getString("state"))).toList();
        var listenerNames = listeners.stream().map(listener -> listener.getString("nodeName")).collect(Collectors.toSet());
        require(!inventory.getBoolean("partial", true) && listenerNames.equals(expectedNames),
                "Management did not observe listening TCP communication sockets for all demo nodes");

        var local = listeners.stream().filter(listener -> DemoManagement.NODE_NAME.equals(listener.getString("nodeName")))
                .findFirst().orElseThrow();
        String id = local.getString("id");
        String path = "/mgt/tcp-servers/detail?id=" + URLEncoder.encode(id, StandardCharsets.UTF_8);
        var detail = new JsonObject(send(https, request(secure(path)).header("Authorization", basic).GET(), 200))
                .getJsonObject("server");
        require(id.equals(detail.getString("id")) && detail.getJsonObject("address").getInteger("port", -1) == basePort + 16
                && detail.getLong("activeConnections", -1) >= 0 && detail.getLong("bytesRead", -1) >= 0,
                "Management did not resolve the TCP listener and its counters");
    }

    private void verifyHttpListeners(String basic, Set<String> expectedNames)
            throws IOException, InterruptedException {
        var inventory = new JsonObject(send(https, request(secure("/mgt/http-servers/list"))
                .header("Authorization", basic).GET(), 200));
        var listeners = inventory.getJsonArray("servers").streamAsJsonObject()
                .filter(listener -> "listening".equals(listener.getString("state"))).toList();
        var listenerNames = listeners.stream().map(listener -> listener.getString("nodeName")).collect(Collectors.toSet());
        var expectedListeners = new HashSet<>(expectedNames);
        expectedListeners.remove("eventbus");
        require(!inventory.getBoolean("partial", true) && listenerNames.equals(expectedListeners),
                "Management did not observe all of the demo's listening HTTP servers");

        var gateway = listeners.stream().filter(listener -> "gateway".equals(listener.getString("kind")))
                .findFirst().orElseThrow(() -> new IOException("Missing HTTP gateway diagnostics"));
        require(gateway.getJsonObject("statusCodes").getLong("200", 0) > 0,
                "The HTTP gateway reported no successful responses to the demo traffic");

        var management = listeners.stream().filter(listener -> DemoManagement.NODE_NAME.equals(listener.getString("nodeName")))
                .findFirst().orElseThrow(() -> new IOException("Missing Management HTTPS listener"));
        String id = management.getString("id");
        String path = "/mgt/http-servers/detail?id=" + URLEncoder.encode(id, StandardCharsets.UTF_8);
        var detail = new JsonObject(send(https, request(secure(path)).header("Authorization", basic).GET(), 200))
                .getJsonObject("server");
        require(id.equals(detail.getString("id")) && detail.getBoolean("tls", false)
                && detail.getJsonObject("address").getInteger("port", -1) == basePort + 5
                && detail.getLong("completedRequests", 0) > 0,
                "Management did not resolve the HTTPS listener and its completed requests");
    }

    private void verifyQueueJobs(String basic) throws IOException, InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(18).toNanos();
        do {
            var listing = readManagement("/mgt/queues/list", basic);
            var queues = listing.getJsonArray("queues");
            var inbox = queues.streamAsJsonObject().filter(item -> DemoQueues.INBOX.equals(item.getString("name")))
                    .findFirst().orElse(null);
            var worker = queues.streamAsJsonObject().filter(item -> DemoQueues.WORKER.equals(item.getString("name")))
                    .findFirst().orElse(null);
            if (!listing.getBoolean("partial", true) && inbox != null && worker != null
                    && inbox.getLong("depth", 0) > 0 && worker.getLong("waiting", 0) > 0
                    && worker.getLong("running", 0) == 1 && worker.getLong("completed", 0) > 0
                    && worker.getLong("failed", 0) > 0) {
                require("QueueCache".equals(inbox.getString("kind")) && inbox.getLong("capacity", 0) == DemoQueues.CAPACITY,
                        "Management reported the wrong inbox capacity");
                require("QueueWorker".equals(worker.getString("kind")) && worker.getInteger("parallelism", 0) == 1,
                        "Management reported the wrong worker configuration");
                var store = queueDetail(inbox, basic).getJsonArray("nodes");
                require(store.streamAsJsonObject().anyMatch(node -> worker.getString("nodeId").equals(node.getString("nodeId"))
                        && node.getBoolean("store", false) && node.getLong("depth", 0) > 0),
                        "Management did not report the inbox on the worker's node");
                var workerDetail = queueDetail(worker, basic);
                require(DemoQueues.BACKING_CACHE.equals(workerDetail.getString("backingCacheName"))
                        && workerDetail.getLong("completed", 0) > 0 && workerDetail.getLong("failed", 0) > 0,
                        "Management did not resolve the order worker and its job counters");
                return;
            }
            Thread.sleep(Duration.ofMillis(350));
        } while (System.nanoTime() < deadline);
        throw new IOException("Management did not observe waiting, running, completed and failed demo jobs");
    }

    private JsonObject queueDetail(JsonObject summary, String basic) throws IOException, InterruptedException {
        String id = summary.getString("id");
        var queue = readManagement("/mgt/queues/detail?id=" + URLEncoder.encode(id, StandardCharsets.UTF_8), basic)
                .getJsonObject("queue");
        require(id.equals(queue.getString("id")), "Management returned an unrelated queue");
        return queue;
    }

    private void verifyConsumerTraffic(String basic) throws IOException, InterruptedException {
        String topic = DemoNode.EVENT_TOPIC;
        var list = readManagement("/mgt/consumers/list", basic);
        require(!list.getBoolean("partial", true) && list.getJsonArray("consumers").streamAsJsonObject()
                .anyMatch(item -> topic.equals(item.getString("topic")) && "active".equals(item.getString("status"))
                        && item.getJsonObject("metrics").getLong("receivedMessages", 0) > 0),
                "Management did not list the active dispatch consumer and its deliveries");
        var detail = readManagement("/mgt/consumers/detail?topic=" + URLEncoder.encode(topic, StandardCharsets.UTF_8), basic)
                .getJsonObject("consumer");
        require(detail.getJsonArray("nodes").streamAsJsonObject().anyMatch(node ->
                "eventbus".equals(node.getString("name")) && "active".equals(node.getString("status"))
                        && node.getJsonObject("metrics").getLong("processedMessages", 0) > 0
                        && node.getJsonArray("registrations").size() > 0),
                "Management did not resolve the dispatch consumer's node and registration metrics");
    }

    private void verifyTelemetry(String basic, JsonArray nodes) throws IOException, InterruptedException {
        String ordersId = nodeId(nodes, "orders");
        String eventBusId = nodeId(nodes, "eventbus");
        long startedAt = System.currentTimeMillis();
        pulse();

        long deadline = System.nanoTime() + Duration.ofSeconds(12).toNanos();
        do {
            var latest = new JsonArray(send(https, request(secure("/mgt/telemetry/latest"))
                    .header("Authorization", basic).GET(), 200));
            var dispatch = telemetryRecord(latest, "orders.dispatch", "HTTP", ordersId, "orders", startedAt,
                    Map.of("service", "orders", "statusCode", 200));
            var event = telemetryRecord(latest, DemoNode.EVENT_TOPIC, "EVENTBUS", eventBusId, "eventbus", startedAt,
                    Map.of("service", "orders", "event", "order-dispatched", "processedBy", "eventbus"));
            if (dispatch != null && event != null) {
                System.out.println("Verified Management telemetry " + dispatch.encode());
                System.out.println("Verified Management telemetry " + event.encode());
                return;
            }
            Thread.sleep(Duration.ofMillis(250));
        } while (System.nanoTime() < deadline);
        throw new IOException("Management did not return fresh HTTP and EventBus telemetry with their source and payload fields");
    }

    private static String nodeId(JsonArray nodes, String name) throws IOException {
        return nodes.streamAsJsonObject().filter(node -> name.equals(node.getString("name")))
                .map(node -> node.getString("nodeId")).filter(id -> id != null && !id.isBlank())
                .findFirst().orElseThrow(() -> new IOException("Missing node ID for " + name));
    }

    private static JsonObject telemetryRecord(JsonArray records, String id, String type, String nodeId, String nodeName,
            long startedAt, Map<String, ?> payload) {
        return records.streamAsJsonObject().filter(record -> id.equals(record.getString("id"))
                && type.equals(record.getString("type")) && nodeId.equals(record.getString("sourceNodeId"))
                && nodeName.equals(record.getString("sourceNodeName")) && record.getLong("timestamp", 0) >= startedAt
                && payload.equals(record.getValue("payload"))).findFirst().orElse(null);
    }

    private JsonObject readManagement(String path, String basic) throws IOException, InterruptedException {
        return new JsonObject(send(https, request(secure(path)).header("Authorization", basic).GET(), 200));
    }

    private JsonObject post(URI uri, JsonObject body) throws IOException, InterruptedException {
        return new JsonObject(send(http, request(uri).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.encode())), 200));
    }

    private static JsonObject read(HttpClient client, URI uri, int expected) throws IOException, InterruptedException {
        return new JsonObject(send(client, request(uri).GET(), expected));
    }

    static void verifyService(HttpClient client, URI uri, String name) throws IOException, InterruptedException {
        JsonObject body = read(client, uri, 200);
        require(name.equals(body.getString("service")) && "up".equals(body.getString("status")),
                uri + " did not return the expected status for " + name);
    }

    private static HttpRequest.Builder request(URI uri) {
        return HttpRequest.newBuilder(uri).timeout(TIMEOUT);
    }

    private static String send(HttpClient client, HttpRequest.Builder request, int expected)
            throws IOException, InterruptedException {
        HttpRequest built = request.build();
        var reply = client.send(built, HttpResponse.BodyHandlers.ofString());
        require(reply.statusCode() == expected, built.method() + " " + built.uri().getPath() + " returned "
                + reply.statusCode() + ", expected " + expected);
        return reply.body();
    }

    private static void require(boolean condition, String message) throws IOException {
        if (!condition) {
            throw new IOException(message);
        }
    }

    private URI local(int portOffset, String path) {
        return URI.create("http://127.0.0.1:" + (basePort + portOffset) + path);
    }

    private URI secure(String path) {
        return URI.create("https://127.0.0.1:" + (basePort + 5) + path);
    }

    static SSLContext trustCertificate(Path certificate) throws Exception {
        KeyStore trust = KeyStore.getInstance(KeyStore.getDefaultType());
        trust.load(null, null);
        try (var input = Files.newInputStream(certificate)) {
            trust.setCertificateEntry("management-demo", CertificateFactory.getInstance("X.509").generateCertificate(input));
        }
        var managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        managers.init(trust);
        var tls = SSLContext.getInstance("TLS");
        tls.init(null, managers.getTrustManagers(), null);
        return tls;
    }

    @Override
    public void close() {
        http.close();
        https.close();
    }
}
