package com.approok.examples.auth;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.auth.AuthApplication;
import com.approok.core.Context;
import com.approok.core.app.SecurityProfile;
import com.approok.core.json.Json;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.examples.support.ExampleSupport;
import com.approok.examples.support.LoopbackTls;
import com.approok.security.user.UserRepository;

class AuthServiceLauncherTest {
    private static final String HOST = "127.0.0.1";
    private static final String NAME = "temporary-user";
    private static final String TOPIC = "example.auth.validate";
    private final String password = UUID.randomUUID().toString();
    private final Map<String, String> environment = Map.of("APPROOK_AUTH_EXAMPLE_USERNAME", NAME,
            "APPROOK_AUTH_EXAMPLE_PASSWORD", password, "APPROOK_AUTH_EXAMPLE_ROLE", "EXAMPLE_READER");
    @TempDir Path directory;

    private UserRepository users() {
        return AuthServiceLauncher.exampleUsers(environment::get);
    }

    @Test
    void rejectsMissingRepositoryAndMissingCredentialsBeforeStartup() throws Exception {
        try (var tls = LoopbackTls.create()) {
            var ports = ports();
            var args = write(settings(tls, ports));
            assertThrows(IllegalArgumentException.class, () -> AuthServiceLauncher.start(args, null));
            assertThrows(IllegalArgumentException.class, () -> AuthServiceLauncher.start(args, new UserRepository() {
                @Override public void initUsers() {}
            }));
            for (var missing : environment.keySet()) {
                assertThrows(IllegalArgumentException.class,
                        () -> AuthServiceLauncher.run(args, key -> key.equals(missing) ? null : environment.get(key)));
            }
            assertClosed(ports);
        }
    }

    @Test
    void rejectsPlainHttpAndMissingLoginSettingsBeforeListening() throws Exception {
        try (var tls = LoopbackTls.create()) {
            var ports = ports();
            var config = settings(tls, ports);
            var users = users();
            config.getJsonObject("endPointConfig").put("ssl", false);
            var plaintext = write(config);
            assertThrows(IllegalArgumentException.class, () -> AuthServiceLauncher.start(plaintext, users));
            assertClosed(ports);

            config.getJsonObject("endPointConfig").put("ssl", true);
            config.getJsonObject("authOptions").remove("otpConfig");
            var missingMode = write(config);
            var failure = assertThrows(ExecutionException.class, () -> AuthServiceLauncher.start(missingMode, users));
            assertInstanceOf(IllegalArgumentException.class, failure.getCause());
            assertClosed(ports);
        }
    }

    @Test
    void unavailableHealthListenerPreventsHttpsStartup() throws Exception {
        try (var tls = LoopbackTls.create()) {
            var ports = ports();
            var args = write(settings(tls, ports));
            var users = users();
            try (var occupied = local(ports.health())) {
                var failure = assertThrows(ExecutionException.class, () -> AuthServiceLauncher.start(args, users));
                assertInstanceOf(IOException.class, failure.getCause());
                assertTrue(occupied.isBound());
            }
            assertClosed(ports);
        }
    }

    @Test
    void rejectsBadArgumentsAndIncompleteSettings() throws Exception {
        var users = users();
        assertThrows(IllegalArgumentException.class, () -> AuthServiceLauncher.start(new String[0], users));
        var args = write(new JsonObject().put("type", "AuthApp"));
        assertThrows(IllegalArgumentException.class, () -> AuthServiceLauncher.start(args, users));
        Files.writeString(Path.of(args[2]), "{\"incomplete\":\"" + password);
        var failure = assertThrows(IllegalArgumentException.class, () -> AuthServiceLauncher.start(args, users));
        assertEquals("Invalid AuthApp JSON", failure.getMessage());
        assertNull(failure.getCause());
    }

    @Test
    void invalidProfileAndFailedRepositoryBindingLeaveBothPortsClosed() throws Exception {
        try (var tls = LoopbackTls.create()) {
            var ports = ports();
            var config = settings(tls, ports);
            config.getJsonObject("appRookConfig").put("securityProfile", "Development");
            var invalid = write(config);
            var users = users();
            assertThrows(ExecutionException.class, () -> AuthServiceLauncher.start(invalid, users));
            assertClosed(ports);

            var broken = new UserRepository() {
                @Override public void initUsers() {}
                @Override public UserRepository setContext(Context context) {
                    throw new IllegalStateException("Synthetic repository unavailable");
                }
            };
            broken.setUsers(users.getUsers());
            var valid = write(settings(tls, ports));
            var failure = assertThrows(ExecutionException.class, () -> AuthServiceLauncher.start(valid, broken));
            assertEquals("Synthetic repository unavailable", failure.getCause().getMessage());
            assertClosed(ports);
        }
    }

    @Test
    void bindsUsersBeforeListeningAndServesUntilStopped() throws Exception {
        try (var tls = LoopbackTls.create();
                var client = HttpClient.newBuilder().sslContext(tls.clientContext())
                        .connectTimeout(Duration.ofSeconds(3)).build()) {
            var ports = ports();
            var repository = new UserRepository() {
                boolean checked;
                @Override public void initUsers() {}
                @Override public UserRepository setContext(Context context) {
                    if (!checked) {
                        assertFalse(((AuthApplication) context).isAcceptingHttpTraffic());
                        assertClosed(ports);
                        checked = true;
                    }
                    return super.setContext(context);
                }
            };
            repository.setUsers(users().getUsers());
            try (var service = AuthServiceLauncher.start(write(settings(tls, ports)), repository)) {
                var auth = (AuthApplication) service.getApplication();
                assertTrue(repository.checked);
                assertSame(repository, auth.getUserRepository());
                assertSame(repository, auth.getAuthProvider().getUserRepository());
                assertEquals(SecurityProfile.PRODUCTION, SecurityProfile.forDeployment(auth));
                assertEquals(200, health(client, ports, "/livez"));
                assertEquals(200, health(client, ports, "/readyz"));
                var credentials = new JsonObject().put("userName", NAME).put("password", UUID.randomUUID().toString());
                post(client, ports, "login", credentials, 401);
                credentials.put("password", password);
                var login = post(client, ports, "login", credentials, 200);
                assertEquals("succeeded", login.getString("status"));
                var verified = post(client, ports, "verifyToken", new JsonObject().put("token", login.getString("token")), 200);
                assertEquals(NAME, verified.getString("userName"));
                assertEquals(200, health(client, ports, "/readyz"));
                repository.setUsers(List.of());
                assertEquals(503, health(client, ports, "/readyz"));
                assertEquals(200, health(client, ports, "/livez"));
                ExampleSupport.<Void>await(service::stop);
                assertFalse(auth.isAcceptingHttpTraffic());
                assertTrue(auth.getContextEventLoopGroup().isTerminated());
                assertTrue(auth.getWorkerEventLoopGroup().isTerminated());
            }
            awaitRefusal(ports.auth());
            awaitRefusal(ports.health());
        }
    }

    @Test
    void launcherStaysRunningUntilInterrupted() throws Exception {
        try (var tls = LoopbackTls.create(); var client = HttpClient.newBuilder()
                .sslContext(tls.clientContext()).connectTimeout(Duration.ofSeconds(3)).build()) {
            var ports = ports();
            var args = write(settings(tls, ports));
            var task = new FutureTask<Void>(() -> {
                AuthServiceLauncher.run(args, environment::get);
                return null;
            });
            var launcher = Thread.startVirtualThread(task);
            try {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
                while (!task.isDone() && System.nanoTime() < deadline) {
                    try {
                        if (health(client, ports, "/readyz") == 200) break;
                    } catch (ConnectException starting) {
                        // The health socket opens only after the repository is bound.
                    }
                    TimeUnit.MILLISECONDS.sleep(25);
                }
                assertFalse(task.isDone());
                assertEquals(200, health(client, ports, "/readyz"));
                var login = new JsonObject().put("userName", NAME).put("password", password);
                assertEquals("succeeded", post(client, ports, "login", login, 200).getString("status"));
                assertFalse(task.isDone());
            } finally {
                launcher.interrupt();
                task.get(15, TimeUnit.SECONDS);
            }
            awaitRefusal(ports.auth());
            awaitRefusal(ports.health());
        }
    }

    private String[] write(JsonObject config) throws IOException {
        var file = Files.writeString(directory.resolve("application.json"), config.encode());
        return new String[]{"-c", "--f", file.toString()};
    }

    private static JsonObject settings(LoopbackTls tls, Ports ports) {
        var ssl = new JsonObject(Json.encode(tls.serverConfig()));
        return new JsonObject().put("type", "AuthApp").put("name", "auth-service-test")
                .put("appRookConfig", new JsonObject().put("contextThreadCount", 1).put("workerThreadCount", 1)
                        .put("securityProfile", "Production"))
                .put("eventBusConfig", new JsonObject())
                .put("endPointConfig", new JsonObject().put("host", HOST).put("port", ports.auth())
                        .put("rootPath", "/auth").put("workerThreads", 1).put("ssl", true).put("sslConfiguration", ssl)
                        .put("httpSecurityConfig", new JsonObject().put("authType", "TOKEN")
                                .put("authTokenValidationAnnounceAddress", TOPIC)))
                .put("authOptions", new JsonObject().put("algoritmName", "RS256").put("sslConfig", ssl)
                        .put("otpConfig", new JsonObject().put("mode", "DISABLED")).put("tokenValidationAddress", TOPIC))
                .put("cipherOptions", new JsonObject().put("algorithm", "RSA").put("allowAPIAccess", false))
                .put("healthConfig", new JsonObject().put("enabled", true).put("host", HOST)
                        .put("port", ports.health()).put("timeoutMs", 250)
                        .put("requiredEventBusTopics", new JsonArray().add(TOPIC)));
    }

    private static int health(HttpClient client, Ports ports, String path) throws Exception {
        var uri = URI.create("http://" + HOST + ":" + ports.health() + path);
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(3)).build();
        return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private static JsonObject post(HttpClient client, Ports ports, String path, JsonObject body, int status) throws Exception {
        var uri = URI.create("https://" + HOST + ":" + ports.auth() + "/auth/" + path);
        var request = HttpRequest.newBuilder(uri).header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(10)).POST(HttpRequest.BodyPublishers.ofString(body.encode())).build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(status, response.statusCode(), path);
        return new JsonObject(response.body());
    }

    private record Ports(int auth, int health) {}

    private static ServerSocket local(int port) throws IOException {
        return new ServerSocket(port, 1, InetAddress.getByName(HOST));
    }

    private static Ports ports() throws IOException {
        try (var auth = local(0); var health = local(0)) {
            return new Ports(auth.getLocalPort(), health.getLocalPort());
        }
    }

    private static void assertClosed(Ports ports) {
        try (var auth = local(ports.auth()); var health = local(ports.health())) {
            assertTrue(auth.isBound() && health.isBound());
        } catch (IOException failure) {
            fail("Auth and health listeners must both be closed", failure);
        }
    }

    // A port can remain reserved by the OS after its listener stops accepting connections.
    private static void awaitRefusal(int port) throws Exception {
        var address = new InetSocketAddress(HOST, port);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        do {
            try (var socket = new Socket()) {
                socket.connect(address, 3000);
            } catch (ConnectException refused) {
                return;
            }
            TimeUnit.MILLISECONDS.sleep(25);
        } while (System.nanoTime() < deadline);
        fail("Listener still accepts connections on port " + port);
    }
}
