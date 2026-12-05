package com.approok.mqtt.broker;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;

import com.approok.core.json.JsonObject;
import com.approok.mqtt.broker.MqttQos1ResumeTest.Peer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Each restart launches a fresh broker JVM with the same private storage directory. */
class MqttBrokerCrashRecoveryTest {
    @TempDir Path directory;

    @Test void offlineDeliverySurvivesCrashImmediatelyAfterPublisherPuback() throws Exception {
        byte[] command = {0, 42, -1};
        try (var broker = start(); var subscriber = new Peer(broker.port); var publisher = new Peer(broker.port)) {
            subscriber.connect("controller", false, false);
            subscriber.subscribe();
            subscriber.disconnectAndAwaitClose();
            publisher.connect("publisher", true, false);
            publisher.publishAndExpectAck(41001, command);
            broker.crash();
        }
        try (var restarted = start(); var subscriber = new Peer(restarted.port)) {
            subscriber.connect("controller", false, true);
            subscriber.puback(subscriber.expectPublish(false, command));
            subscriber.pingBarrier();
        }
    }

    @Test void crashAfterSubscriberPubackReplaysOnlyOutstandingDeliveryWithItsOriginalId() throws Exception {
        byte[] completed = {1}, outstanding = {2}, fresh = {3};
        final int outstandingId;
        try (var broker = start(); var subscriber = new Peer(broker.port); var publisher = new Peer(broker.port)) {
            subscriber.connect("controller", false, false);
            subscriber.subscribe();
            publisher.connect("publisher", true, false);
            publisher.publishAndExpectAck(41002, completed);
            int completedId = subscriber.expectPublish(false, completed);
            publisher.publishAndExpectAck(41003, outstanding);
            outstandingId = subscriber.expectPublish(false, outstanding);
            assertNotEquals(completedId, outstandingId);
            subscriber.puback(completedId);
            subscriber.pingBarrier();
            broker.crash();
        }
        try (var restarted = start(); var subscriber = new Peer(restarted.port); var publisher = new Peer(restarted.port)) {
            subscriber.connect("controller", false, true);
            assertEquals(outstandingId, subscriber.expectPublish(true, outstanding));
            subscriber.puback(outstandingId);
            subscriber.pingBarrier();
            publisher.connect("publisher", true, false);
            publisher.publishAndExpectAck(41004, fresh);
            subscriber.puback(subscriber.expectPublish(false, fresh));
            subscriber.pingBarrier();
        }
    }

    @Test void mqtt5CrashPreservesOnlyOutstandingDeliveryAndKeepsUnsubscribe() throws Exception {
        byte[] acknowledged = {4}, outstanding = {5};
        int outstandingId;
        try (var broker = start(true);
             var subscriber = Mqtt5SessionExpiryTest.peer(broker.port);
             var publisher = Mqtt5SessionExpiryTest.legacyPublisher(broker.port)) {
            Mqtt5SessionExpiryTest.connect(subscriber, "controller-v5", true, 60L, false);
            Mqtt5SessionExpiryTest.subscribe(subscriber);
            publisher.publishAndExpectAck(302, acknowledged);
            subscriber.puback(Mqtt5SessionExpiryTest.expectPublish(subscriber, false, acknowledged));
            subscriber.pingBarrier();
            publisher.publishAndExpectAck(303, outstanding);
            outstandingId = Mqtt5SessionExpiryTest.expectPublish(subscriber, false, outstanding);
            Mqtt5SessionExpiryTest.unsubscribe(subscriber);
            broker.crash();
        }
        try (var broker = start(true);
             var subscriber = Mqtt5SessionExpiryTest.peer(broker.port);
             var publisher = Mqtt5SessionExpiryTest.legacyPublisher(broker.port)) {
            Mqtt5SessionExpiryTest.connect(subscriber, "controller-v5", false, 60L, true);
            assertEquals(outstandingId, Mqtt5SessionExpiryTest.expectPublish(subscriber, true, outstanding));
            subscriber.puback(outstandingId);
            subscriber.pingBarrier();
            publisher.publishAndExpectAck(304, new byte[]{6});
            subscriber.pingBarrier();
        }
    }

    private BrokerProcess start() throws Exception {
        return start(false);
    }

    private BrokerProcess start(boolean mqtt5) throws Exception {
        var ready = Files.createTempDirectory(directory, "child-").resolve("ready");
        String java = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var process = new ProcessBuilder(java, "-cp", classpath, MqttBrokerCrashRecoveryTest.class.getName(),
                ready.toString(), System.getProperty("mqtt.crashTestStore", "journal"), Boolean.toString(mqtt5))
                .directory(directory.toFile()).redirectErrorStream(true).start();
        // Drain the child's pipe so the child never holds a file in the test directory open.
        var output = new ByteArrayOutputStream();
        var reader = Thread.ofVirtual().start(() -> {
            try (var stream = process.getInputStream()) {
                stream.transferTo(output);
            } catch (IOException ignored) {
                // A forceful termination can close the pipe while it is being read.
            }
        });
        try {
            long deadline = System.nanoTime() + SECONDS.toNanos(20);
            while (!Files.exists(ready)) {
                if (process.waitFor(25, MILLISECONDS) || System.nanoTime() >= deadline)
                    throw new AssertionError("Broker failed to become ready");
            }
            return new BrokerProcess(process, Integer.parseInt(Files.readString(ready)), reader);
        } catch (Exception | Error failure) {
            stop(process, reader);
            failure.addSuppressed(new IllegalStateException("Broker output: " + output.toString(StandardCharsets.UTF_8)));
            throw failure;
        }
    }

    private static void stop(Process process, Thread reader) throws InterruptedException {
        if (process.isAlive()) {
            process.destroyForcibly();
        }
        assertTrue(process.waitFor(10, SECONDS), "child broker failed to exit");
        assertTrue(reader.join(Duration.ofSeconds(5)), "child broker output reader failed to exit");
    }

    private record BrokerProcess(Process process, int port, Thread reader) implements AutoCloseable {
        void crash() throws InterruptedException {
            assertTrue(process.isAlive(), "child broker exited before the crash point");
            stop(process, reader);
            assertNotEquals(0, process.exitValue(), "expected abrupt termination");
        }

        @Override public void close() throws InterruptedException {
            stop(process, reader);
        }
    }

    public static void main(String[] args) throws Exception {
        Path ready = Path.of(args[0]);
        var store = new JsonObject().put("type", args[1]);
        if ("journal".equals(args[1])) store.put("directory", "journal");
        var config = new JsonObject(Boolean.parseBoolean(args[2])
                ? "{\"listeners\":[{\"port\":0}],\"protocols\":[\"3.1.1\",\"5\"]}"
                : "{\"listeners\":[{\"port\":0}]}")
                .put("store", store);
        var broker = MqttBrokerTest.application(MqttBrokerConfig.of(config));
        MqttBrokerTest.deploy(broker);
        var portFile = ready.resolveSibling(ready.getFileName() + ".tmp");
        Files.writeString(portFile, Integer.toString(broker.listenerAddresses().getFirst().getPort()));
        Files.move(portFile, ready, StandardCopyOption.ATOMIC_MOVE);
        System.in.read(); // Parent terminates a running JVM without invoking its shutdown hooks.
        MqttBrokerTest.stop(broker);
    }
}
