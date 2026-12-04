package com.approok.mqtt.broker;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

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

    private BrokerProcess start() throws Exception {
        var log = Files.createTempFile(directory, "child-", ".log");
        var ready = log.resolveSibling(log.getFileName() + ".ready");
        String java = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var process = new ProcessBuilder(java, "-cp", classpath, MqttBrokerCrashRecoveryTest.class.getName(),
                ready.toString(), System.getProperty("mqtt.crashTestStore", "journal"))
                .directory(directory.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            long deadline = System.nanoTime() + SECONDS.toNanos(20);
            while (!Files.exists(ready)) {
                if (process.waitFor(25, MILLISECONDS) || System.nanoTime() >= deadline)
                    throw new AssertionError("Broker failed to become ready: " + Files.readString(log));
            }
            return new BrokerProcess(process, Integer.parseInt(Files.readString(ready)));
        } catch (Exception | Error failure) {
            kill(process);
            throw failure;
        }
    }

    private static void kill(Process process) throws InterruptedException {
        process.destroyForcibly();
        assertTrue(process.waitFor(10, SECONDS), "child broker failed to exit");
    }

    private record BrokerProcess(Process process, int port) implements AutoCloseable {
        void crash() throws InterruptedException {
            assertTrue(process.isAlive(), "child broker exited before the crash point");
            kill(process);
            assertNotEquals(0, process.exitValue(), "expected abrupt termination");
        }

        @Override public void close() throws InterruptedException {
            if (process.isAlive()) kill(process);
        }
    }

    public static void main(String[] args) throws Exception {
        Path ready = Path.of(args[0]);
        var store = new JsonObject().put("type", args[1]);
        if ("journal".equals(args[1])) store.put("directory", "journal");
        var config = new JsonObject("{\"listeners\":[{\"port\":0}]}").put("store", store);
        var broker = MqttBrokerTest.application(MqttBrokerConfig.of(config));
        MqttBrokerTest.deploy(broker);
        var portFile = ready.resolveSibling(ready.getFileName() + ".tmp");
        Files.writeString(portFile, Integer.toString(broker.listenerAddresses().getFirst().getPort()));
        Files.move(portFile, ready, StandardCopyOption.ATOMIC_MOVE);
        System.in.read(); // Parent terminates a running JVM without invoking its shutdown hooks.
        MqttBrokerTest.stop(broker);
    }
}
