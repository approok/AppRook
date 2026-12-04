package com.approok.web.app;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import com.approok.core.json.*;
import static org.junit.jupiter.api.Assertions.*;

final class ClusterProcessTestSupport implements AutoCloseable {
    final Path output = Files.createDirectories(Path.of("target", "cluster-verification", UUID.randomUUID().toString())).toAbsolutePath();
    final String cluster = "gateway-verification-" + UUID.randomUUID();
    final List<Node> processes = new ArrayList<>();
    final int discoveryPort = freePort();
    final java.net.http.HttpClient client = java.net.http.HttpClient.newBuilder().version(java.net.http.HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(2)).build();
    ClusterProcessTestSupport() throws IOException {}
    static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) { return socket.getLocalPort(); }
    }
    final class Node implements AutoCloseable {
        final String name;
        final int httpPort;
        final Process process;
        final Path log;
        final BlockingQueue<JsonObject> messages = new LinkedBlockingQueue<>();
        final BufferedWriter input;
        Node(String role, String name) throws Exception {
            this.name = name; this.httpPort = freePort(); this.log = output.resolve(name + ".log");
            String java = Path.of(System.getProperty("java.home"), "bin", System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString();
            String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
            process = new ProcessBuilder(java, "-Xms32m", "-Xmx192m", "-Dio.netty.eventLoopThreads=2", "-Dio.netty.leakDetection.level=paranoid",
                    "-cp", classpath, ClusterProcessNode.class.getName(), role, name, cluster, Integer.toString(discoveryPort),
                    Integer.toString(freePort()), Integer.toString(httpPort)).redirectErrorStream(true).start();
            input = process.outputWriter(StandardCharsets.UTF_8);
            Thread.ofPlatform().daemon().name("cluster-log-" + name).start(() -> {
                try (BufferedReader reader = process.inputReader(StandardCharsets.UTF_8); BufferedWriter writer = Files.newBufferedWriter(log)) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        writer.write(line); writer.newLine(); writer.flush();
                        int marker = line.indexOf("HARNESS ");
                        if (marker >= 0) messages.add(new JsonObject(line.substring(marker + 8)));
                    }
                } catch (Exception failure) { messages.add(new JsonObject().put("error", failure.toString())); }
            });
        }
        void ready() throws Exception {
            JsonObject result = messages.poll(40, TimeUnit.SECONDS);
            assertNotNull(result, () -> "No readiness from " + name + ":\n" + tail());
            assertTrue(Boolean.TRUE.equals(result.getBoolean("ready")), result.encode());
        }
        synchronized JsonObject command(String operation) throws Exception { return command(new JsonObject().put("op", operation)); }
        synchronized JsonObject command(JsonObject command) throws Exception {
            String id = UUID.randomUUID().toString(); command.put("id", id);
            input.write(command.encode()); input.newLine(); input.flush();
            JsonObject response = messages.poll(8, TimeUnit.SECONDS);
            assertNotNull(response, () -> "No command response from " + name + ":\n" + tail());
            assertEquals(id, response.getString("id"), response.encode()); assertNull(response.getString("error"), response.encode());
            return response;
        }
        Set<String> candidates(String method, String path) throws Exception {
            JsonObject response = command(new JsonObject().put("op", "candidates").put("method", method).put("path", path));
            JsonArray names = response.getJsonArray("names"); Set<String> found = new HashSet<>();
            if (names != null) for (int i = 0; i < names.size(); i++) found.add(names.getString(i));
            return found;
        }
        void route(String op, String method, String path) throws Exception { command(new JsonObject().put("op", op).put("method", method).put("path", path)); }
        JsonObject stats(boolean gc) throws Exception { return command(new JsonObject().put("op", "stats").put("gc", gc)); }
        String tail() {
            try { List<String> lines = Files.readAllLines(log); return String.join("\n", lines.subList(Math.max(0, lines.size() - 35), lines.size())); }
            catch (Exception ignored) { return "Process alive=" + process.isAlive(); }
        }
        public void close() throws Exception {
            if (process.isAlive()) { process.destroyForcibly(); assertTrue(process.waitFor(5, TimeUnit.SECONDS)); }
            input.close();
        }
    }
    Node start(String role, String name) throws Exception {
        Node node = new Node(role, name); processes.add(node); node.ready(); return node;
    }
    java.net.http.HttpResponse<String> request(Node gateway, String method, String path) throws Exception {
        var request = java.net.http.HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + gateway.httpPort + "/api" + path))
                .timeout(Duration.ofSeconds(6)).method(method, java.net.http.HttpRequest.BodyPublishers.noBody()).build();
        return client.send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
    }
    interface CheckedCondition { boolean get() throws Exception; }
    static void await(CheckedCondition condition, int seconds, String message) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (System.nanoTime() < end) { if (condition.get()) return; Thread.sleep(100); }
        fail(message);
    }
    public void close() throws Exception {
        Collections.reverse(processes);
        for (Node node : processes) node.close();
        client.close();
    }
}
