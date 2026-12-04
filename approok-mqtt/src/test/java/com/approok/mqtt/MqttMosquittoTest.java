package com.approok.mqtt;

import static com.approok.mqtt.MqttSensorExample.await;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.approok.core.app.EventBusApplication;
import com.approok.core.async.Future;
import com.approok.core.async.Promise;
import com.approok.core.json.JsonObject;

import io.netty.util.concurrent.SingleThreadEventExecutor;
import io.reactivex.disposables.Disposable;

@EnabledIfSystemProperty(named = "mqtt.port", matches = "\\d+")
final class MqttMosquittoTest {
    private final int port = Integer.getInteger("mqtt.port", 1883);
    private final EventBusApplication app = MqttSensorExample.application();
    private final String topic = "approok/mqtt-it/" + UUID.randomUUID();

    @ParameterizedTest
    @ValueSource(strings = {"3.1.1", "5"})
    void standaloneSensorExampleReleasesItsTransport(String version, @TempDir Path directory) throws Exception {
        String executable = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        String java = Path.of(System.getProperty("java.home"), "bin", executable).toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Path output = directory.resolve("sensor-example.log");
        Process child = new ProcessBuilder(java, "-cp", classpath, MqttSensorExample.class.getName(),
                version, "127.0.0.1", Integer.toString(port))
                .redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            assertTrue(child.waitFor(12, SECONDS), "Standalone MQTT example kept a transport thread running");
            String console = Files.readString(output);
            assertEquals(0, child.exitValue(), console);
            assertTrue(console.contains("MQTT " + version + " PUBACK and subscription delivery"), console);
        } finally {
            if (child.isAlive()) {
                child.destroyForcibly().waitFor(5, SECONDS);
            }
        }
    }

    @AfterEach
    void stopContext() throws Exception {
        MqttSensorExample.stop(app);
    }

    @ParameterizedTest
    @ValueSource(strings = {"3.1.1", "5"})
    void sensorRoundTrip(String version) throws Exception {
        var config = MqttSensorExample.configuration(version).put("port", port).put("clientId", id());
        var reading = MqttSensorExample.run(app, MqttConfig.of(config));
        assertEquals("sensor-07", reading.getString("sensorId"));
        assertEquals(22.5, reading.getDouble("celsius"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"3.1.1", "5"})
    void pendingHandlerDoesNotBlockRedeliveryAfterReconnect(String version) throws Exception {
        try (var relay = new TcpRelay(port)) {
            var subscriber = client(settings(version, relay.port(), true));
            var publisher = client(settings(version, port, false));
            var first = Promise.<Void>promise();
            var second = Promise.<Void>promise();
            var replies = new LinkedBlockingQueue<Future<Void>>();
            replies.add(first.future());
            replies.add(second.future());
            replies.add(Future.succeededFuture());
            var deliveries = new LinkedBlockingQueue<String>();
            try {
                var subscription = subscriber.subscribe("input", incoming -> {
                    deliveries.add(incoming.json().getString("id"));
                    return replies.remove();
                });
                await(subscriber.start());
                await(subscription);
                await(publisher.start());
                await(publisher.publish("output", message("retry")));
                assertEquals("retry", deliveries.poll(5, SECONDS));
                relay.pause();
                waitUntil(() -> !subscriber.isConnected());
                relay.resume();
                assertEquals("retry", deliveries.poll(6, SECONDS));
                // The first connection's handler resolves after the broker has redelivered.
                first.complete();
                relay.pause();
                waitUntil(() -> !subscriber.isConnected());
                relay.resume();
                assertEquals("retry", deliveries.poll(6, SECONDS), "old handler must not ACK the new delivery");
                second.complete();
                await(subscriber.closeAsync());
            } finally {
                await(subscriber.closeAsync());
                await(publisher.closeAsync());
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"3.1.1", "5"})
    void restoresSubscriptionsWhenBrokerSessionIsGone(String version) throws Exception {
        try (var relay = new TcpRelay(port)) {
            var subscriber = client(settings(version, relay.port(), false));
            var publisher = client(settings(version, port, false));
            var seen = new CompletableFuture<String>();
            try {
                var subscribed = subscriber.subscribe("input", incoming -> {
                    seen.complete(incoming.json().getString("id"));
                    return Future.succeededFuture();
                });
                await(subscriber.start());
                await(subscribed);
                await(publisher.start());
                relay.pause();
                waitUntil(() -> !subscriber.isConnected());
                // A retained message proves resubscription without a race against its SUBACK.
                await(publisher.publish("retained", message("restored")));
                relay.resume();
                assertEquals("restored", seen.get(6, SECONDS));
            } finally {
                await(subscriber.closeAsync());
                await(publisher.publish("retained", MqttMessage.bytes(new byte[0])));
                await(publisher.closeAsync());
            }
        }
    }

    @Test
    void handlerFailureLeavesDeliveryUnacknowledged() throws Exception {
        var options = settings("5", port, true);
        options.getJsonObject("session").put("cleanStart", false);
        var subscriber = client(options);
        var publisher = client(settings("5", port, false));
        try {
            var subscribed = subscriber.subscribe("input", incoming -> Future.failedFuture("handler failure"));
            await(subscriber.start());
            await(subscribed);
            await(publisher.start());
            await(publisher.publish("output", message("unprocessed")));
            var failure = assertThrows(ExecutionException.class, () -> await(subscriber.completion()));
            assertEquals("handler failure", failure.getCause().getCause().getMessage());

            var resumed = client(options);
            var seen = new CompletableFuture<String>();
            try {
                var ready = resumed.subscribe("input", incoming -> {
                    seen.complete(incoming.json().getString("id"));
                    return Future.succeededFuture();
                });
                await(resumed.start());
                var active = await(ready);
                assertEquals("unprocessed", seen.get(5, SECONDS));
                await(active.cancel());
            } finally {
                await(resumed.closeAsync());
            }
        } finally {
            await(subscriber.closeAsync());
            await(publisher.closeAsync());
        }
    }

    @Test
    void retainedBinaryAndQosZeroReceipt() throws Exception {
        var publisher = client(settings("5", port, false));
        var subscriber = client(settings("5", port, false));
        try {
            await(publisher.start());
            var receipt = await(publisher.publish("qosZeroRetained", MqttMessage.bytes(new byte[]{0, 1, -1})));
            assertFalse(receipt.brokerConfirmed());
            assertTrue(receipt.reasonCode().isEmpty());
            // A QoS 1 round trip on the same socket ensures the retained write was processed.
            await(publisher.publish("output", message("barrier")));
            var seen = new CompletableFuture<MqttDelivery>();
            var ready = subscriber.subscribe("input", delivery -> {
                seen.complete(delivery);
                return Future.succeededFuture();
            });
            await(subscriber.start());
            await(ready);
            var delivery = seen.get(5, SECONDS);
            assertEquals(0, delivery.qos());
            assertTrue(delivery.retained());
            assertArrayEquals(new byte[]{0, 1, -1}, delivery.payload());
        } finally {
            await(subscriber.closeAsync());
            await(publisher.publish("retained", MqttMessage.bytes(new byte[0])));
            await(publisher.closeAsync());
        }
    }

    @Test
    void publishTimeoutRetainsDriverSlotUntilOperationSettles() throws Exception {
        try (var relay = new TcpRelay(port)) {
            var config = settings("5", relay.port(), false).put("publishTimeoutMillis", 180);
            config.getJsonObject("limits").put("maxPendingPublishes", 1);
            var publisher = client(config);
            try {
                await(publisher.start());
                relay.withholdReplies = true;
                var failure = assertThrows(ExecutionException.class,
                        () -> await(publisher.publish("output", message("no-ack"))));
                assertEquals(MqttPublishException.Outcome.UNKNOWN_OUTCOME,
                        ((MqttPublishException) failure.getCause()).outcome());
                var full = assertThrows(ExecutionException.class,
                        () -> await(publisher.publish("output", message("full"))));
                assertEquals(MqttPublishException.Outcome.NOT_SENT,
                        ((MqttPublishException) full.getCause()).outcome());
            } finally {
                relay.withholdReplies = false;
                await(publisher.closeAsync());
            }
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "mqtt.tls.port", matches = "\\d+")
    void verifiesTlsPeerAndHostname() throws Exception {
        int securePort = Integer.getInteger("mqtt.tls.port");
        var tls = new JsonObject().put("enabled", true).put("caCertificate", System.getProperty("mqtt.tls.ca"));
        var config = settings("5", securePort, false).put("tls", tls).put("host", "localhost");
        var secure = client(config);
        try {
            var release = blockWorkers();
            try {
                var started = secure.start();
                assertContextResponsive();
                assertFalse(started.isComplated());
            } finally {
                release.countDown();
            }
            await(secure.start());
            assertTrue(await(secure.publish("output", message("tls"))).brokerConfirmed());
        } finally {
            await(secure.closeAsync());
        }
        var wrongHost = client(config.put("host", "127.0.0.1").put("clientId", id()));
        try {
            var failure = assertThrows(ExecutionException.class, () -> await(wrongHost.start()));
            assertTrue(hasTlsFailure(failure));
        } finally {
            await(wrongHost.closeAsync());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"3.1.1", "5"})
    @EnabledIfSystemProperty(named = "mqtt.auth.port", matches = "\\d+")
    void authenticatesAgainWhenConnectionRecovers(String version) throws Exception {
        try (var relay = new TcpRelay(Integer.getInteger("mqtt.auth.port"))) {
            var config = settings(version, relay.port(), true)
                    .put("username", System.getenv("APPROOK_MQTT_TEST_USERNAME"))
                    .put("password", System.getenv("APPROOK_MQTT_TEST_PASSWORD"));
            var publisher = client(config);
            try {
                await(publisher.start());
                await(publisher.publish("output", message("before")));
                relay.pause();
                waitUntil(() -> !publisher.isConnected());
                relay.resume();
                waitUntil(publisher::isConnected);
                assertTrue(await(publisher.publish("output", message("after"))).brokerConfirmed());
            } finally {
                await(publisher.closeAsync());
            }

            var wrong = client(config.put("clientId", id()).put("password", "invalid-fixture-password"));
            try {
                assertThrows(ExecutionException.class, () -> await(wrong.start()));
            } finally {
                await(wrong.closeAsync());
            }
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "mqtt.auth.port", matches = "\\d+")
    void exposesBrokerRejectionInMqtt5PublishReceiptFailure() throws Exception {
        var config = settings("5", Integer.getInteger("mqtt.auth.port"), false)
                .put("username", System.getenv("APPROOK_MQTT_TEST_USERNAME"))
                .put("password", System.getenv("APPROOK_MQTT_TEST_PASSWORD"));
        config.getJsonObject("publishers").getJsonObject("output").put("topic", "denied/approok-mqtt");
        var publisher = client(config);
        try {
            await(publisher.start());
            var failure = assertThrows(ExecutionException.class,
                    () -> await(publisher.publish("output", message("denied"))));
            var rejection = assertInstanceOf(MqttPublishException.class, failure.getCause());
            assertEquals(MqttPublishException.Outcome.BROKER_REJECTED, rejection.outcome());
            assertEquals(0x87, rejection.reasonCode().orElseThrow());
        } finally {
            await(publisher.closeAsync());
        }
    }


    @Test
    void blockedWorkersKeepOneQueuedDeliveryAcrossRepeatedReconnects() throws Exception {
        var release = blockWorkers();
        try (var relay = new TcpRelay(port)) {
            var options = settings("5", relay.port(), false);
            options.getJsonObject("subscriptions").put("barrier",
                    new JsonObject().put("topicFilter", topic + "/barrier"));
            var subscriber = client(options);
            var publisher = client(settings("5", port, false));
            var received = new LinkedBlockingQueue<String>();
            try {
                await(publisher.start());
                await(publisher.publish("retained", message("0")));
                var ready = subscriber.subscribe("input", incoming -> {
                    received.add(incoming.json().getString("id"));
                    return Future.succeededFuture();
                });
                await(subscriber.start());
                await(ready);
                drainBrokerFrames(subscriber);
                assertEquals(1, pendingWorkerTasks());

                for (int attempt = 1; attempt <= 3; attempt++) {
                    relay.pause();
                    waitUntil(() -> !subscriber.isConnected());
                    await(publisher.publish("retained", message(Integer.toString(attempt))));
                    relay.resume();
                    waitUntil(subscriber::isConnected);
                    drainBrokerFrames(subscriber);
                    assertEquals(1, pendingWorkerTasks(), "reconnect must reuse queued worker wakeups");
                }
                release.countDown();
                assertEquals("3", received.poll(5, SECONDS));
                assertNull(received.poll(200, MILLISECONDS));
            } finally {
                release.countDown();
                await(subscriber.closeAsync());
                await(publisher.publish("retained", MqttMessage.bytes(new byte[0])));
                await(publisher.closeAsync());
            }
        } finally {
            release.countDown();
        }
    }

    @Test
    void missingCaFailsTheSharedStartFutureWithoutBlockingContext(@TempDir Path directory) throws Exception {
        var config = settings("5", port, false).put("tls", new JsonObject().put("enabled", true)
                .put("caCertificate", directory.resolve("missing.pem").toString()));
        var client = client(config);
        var release = blockWorkers();
        try {
            var start = client.start();
            var failures = new AtomicInteger();
            start.onFailure(ignored -> failures.incrementAndGet());
            assertContextResponsive();
            assertFalse(start.isComplated());
            release.countDown();
            var failure = assertThrows(ExecutionException.class, () -> await(start));
            assertEquals("Could not load the MQTT CA certificate", failure.getCause().getMessage());
            assertSame(start, client.start());
            assertEquals(1, failures.get());
        } finally {
            release.countDown();
            await(client.closeAsync());
        }
    }

    @Test
    void shutdownDeadlineDisposesIngressWhilePeerStaysOpen() throws Exception {
        try (var relay = new TcpRelay(port)) {
            var options = settings("5", relay.port(), true).put("shutdownTimeoutMillis", 200);
            var client = client(options);
            await(client.start());
            var transportField = MqttClient.class.getDeclaredField("transport");
            transportField.setAccessible(true);
            var transport = (MqttTransport) transportField.get(client);
            var subscriptionField = MqttTransport.Ingress.class.getDeclaredField("subscription");
            subscriptionField.setAccessible(true);
            var ingress = (Disposable) subscriptionField.get(transport.ingress());
            assertFalse(ingress.isDisposed());

            relay.holdOpenAfterDisconnect = true;
            var error = assertThrows(ExecutionException.class, () -> await(client.closeAsync()));
            assertInstanceOf(TimeoutException.class, error.getCause());
            assertTrue(ingress.isDisposed());
        }
    }

    private CountDownLatch blockWorkers() throws InterruptedException {
        var ready = new CountDownLatch(app.getAppRookConfig().getWorkerThreadCount());
        var release = new CountDownLatch(1);
        for (int worker = 0; worker < app.getAppRookConfig().getWorkerThreadCount(); worker++) {
            app.runOnWorker(ignored -> {
                ready.countDown();
                try {
                    release.await(15, SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
        }
        if (!ready.await(5, SECONDS)) {
            release.countDown();
            fail("AppRook workers did not enter the test barrier");
        }
        return release;
    }

    private int pendingWorkerTasks() {
        int count = 0;
        for (var worker : app.getWorkerEventLoopGroup()) {
            count += ((SingleThreadEventExecutor) worker).pendingTasks();
        }
        return count;
    }

    private void assertContextResponsive() throws Exception {
        var marker = new CompletableFuture<Void>();
        app.runOnContext(ignored -> marker.complete(null));
        marker.get(2, SECONDS);
    }

    private static void drainBrokerFrames(MqttClient subscriber) throws Exception {
        var barrier = await(subscriber.subscribe("barrier", delivery -> Future.succeededFuture()));
        await(barrier.cancel());
    }

    private static boolean hasTlsFailure(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof javax.net.ssl.SSLHandshakeException) {
                return true;
            }
        }
        return false;
    }

    private MqttClient client(JsonObject config) {
        return MqttClient.create(app, MqttConfig.of(config));
    }

    private JsonObject settings(String version, int targetPort, boolean persistent) {
        return new JsonObject()
                .put("protocolVersion", version).put("host", "127.0.0.1").put("port", targetPort)
                .put("clientId", id()).put("connectTimeoutMillis", 3000)
                .put("session", "5".equals(version)
                        ? new JsonObject().put("cleanStart", true).put("sessionExpirySeconds", persistent ? 60 : 0)
                        : new JsonObject().put("cleanSession", !persistent))
                .put("limits", new JsonObject().put("maxPendingDeliveries", 1))
                .put("publishers", new JsonObject()
                        .put("output", new JsonObject().put("topic", topic))
                        .put("retained", new JsonObject().put("topic", topic).put("retain", true))
                        .put("qosZeroRetained", new JsonObject().put("topic", topic).put("retain", true).put("qos", 0)))
                .put("subscriptions", new JsonObject().put("input", new JsonObject().put("topicFilter", topic)));
    }

    private static String id() {
        return "approok-" + UUID.randomUUID();
    }

    private static MqttMessage message(String id) {
        return MqttMessage.json(new JsonObject().put("id", id));
    }

    private static void waitUntil(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertTrue(condition.getAsBoolean(), "MQTT connection did not change state");
    }

    private static final class TcpRelay implements AutoCloseable {
        private final ServerSocket listener;
        private final int targetPort;
        private final BlockingQueue<Socket> sockets = new LinkedBlockingQueue<>();
        private volatile boolean withholdReplies;
        private volatile boolean holdOpenAfterDisconnect;
        private boolean paused;

        private TcpRelay(int targetPort) throws IOException {
            this.targetPort = targetPort;
            listener = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
            Thread.startVirtualThread(this::accept);
        }

        private int port() {
            return listener.getLocalPort();
        }

        private void accept() {
            while (!listener.isClosed()) {
                try {
                    attach(listener.accept());
                } catch (IOException closed) {
                    return;
                }
            }
        }

        private synchronized void attach(Socket client) throws IOException {
            if (paused || listener.isClosed()) {
                client.close();
                return;
            }
            var broker = new Socket(InetAddress.getLoopbackAddress(), targetPort);
            sockets.add(client);
            sockets.add(broker);
            Thread.startVirtualThread(() -> relay(client, broker, false));
            Thread.startVirtualThread(() -> relay(broker, client, true));
        }

        private void relay(Socket input, Socket output, boolean reply) {
            try {
                byte[] bytes = new byte[8192];
                var source = input.getInputStream();
                var target = output.getOutputStream();
                for (int read; (read = source.read(bytes)) >= 0;) {
                    if (!reply || !withholdReplies) {
                        target.write(bytes, 0, read);
                    }
                }
                if (holdOpenAfterDisconnect && !reply) {
                    output.shutdownOutput();
                }
            } catch (IOException disconnected) {
                // Closing either leg deliberately severs the relay.
            } finally {
                if (!holdOpenAfterDisconnect) {
                    closeSocket(input);
                    closeSocket(output);
                }
            }
        }

        private void closeSocket(Socket socket) {
            try {
                socket.close();
            } catch (IOException disconnected) {
                // A concurrent relay or fixture shutdown already closed the socket.
            } finally {
                sockets.remove(socket);
            }
        }

        private synchronized void pause() throws IOException {
            paused = true;
            for (Socket socket : sockets) {
                socket.close();
            }
        }

        private synchronized void resume() {
            paused = false;
        }

        @Override
        public synchronized void close() throws IOException {
            listener.close();
            pause();
        }
    }
}
