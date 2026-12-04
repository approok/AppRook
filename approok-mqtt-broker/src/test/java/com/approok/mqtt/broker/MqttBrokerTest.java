package com.approok.mqtt.broker;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

import com.approok.core.app.AppRookConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonObject;
import com.hivemq.client.mqtt.MqttGlobalPublishFilter;
import com.hivemq.client.mqtt.datatypes.MqttQos;
import com.hivemq.client.mqtt.mqtt3.Mqtt3Client;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MqttBrokerTest {
    @TempDir Path temporary;

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void pahoAndHiveMqExchangeBinaryMessagesInBothDirections(boolean secure) throws Exception {
        String password = UUID.randomUUID().toString();
        Path keys = temporary.resolve("server.p12");
        var tls = secure ? new MqttBrokerConfig.Tls(keys.toString(), "PKCS12", password) : null;
        TrustManagerFactory trust = secure ? createCertificate(keys, password) : null;
        var app = application(new MqttBrokerConfig(null,
                List.of(new MqttBrokerConfig.Listener("127.0.0.1", 0, false, tls)), null, null));
        try {
            deploy(app);
            int port = app.listenerAddresses().getFirst().getPort();
            assertTrue(app.isAcceptingMqttTraffic());
            var builder = Mqtt3Client.builder().identifier("hive").serverHost("127.0.0.1").serverPort(port);
            var options = new MqttConnectOptions();
            options.setMqttVersion(MqttConnectOptions.MQTT_VERSION_3_1_1);
            options.setConnectionTimeout(5);
            if (secure) {
                try (var untrusted = (javax.net.ssl.SSLSocket)
                        javax.net.ssl.SSLSocketFactory.getDefault().createSocket("127.0.0.1", port)) {
                    untrusted.setSoTimeout(5000);
                    assertThrows(javax.net.ssl.SSLHandshakeException.class, untrusted::startHandshake);
                }
                builder.sslConfig().trustManagerFactory(trust).applySslConfig();
                var context = SSLContext.getInstance("TLS");
                context.init(null, trust.getTrustManagers(), null);
                options.setSocketFactory(context.getSocketFactory());
                options.setHttpsHostnameVerificationEnabled(true);
            }
            var hive = builder.buildBlocking();
            var paho = new MqttClient((secure ? "ssl" : "tcp") + "://127.0.0.1:" + port,
                    "paho", new MemoryPersistence());
            paho.setTimeToWait(5000);
            try {
                paho.connect(options);
                hive.connect();
                try (var incoming = hive.publishes(MqttGlobalPublishFilter.ALL)) {
                    var received = new CompletableFuture<byte[]>();
                    paho.subscribe("fabrika/yanit", 0, (topic, msg) -> received.complete(msg.getPayload()));
                    hive.subscribeWith().topicFilter("fabrika/sicaklik").qos(MqttQos.AT_MOST_ONCE).send();
                    byte[] sample = {0, 42, (byte) 255};
                    paho.publish("fabrika/sicaklik", sample, 0, false);
                    assertArrayEquals(sample, incoming.receive(5, SECONDS).orElseThrow().getPayloadAsBytes());
                    hive.publishWith().topic("fabrika/yanit").qos(MqttQos.AT_MOST_ONCE).payload(sample).send();
                    assertArrayEquals(sample, received.get(5, SECONDS));
                    hive.unsubscribeWith().topicFilter("fabrika/sicaklik").send();
                }
            } finally {
                if (paho.isConnected()) paho.disconnect();
                paho.close();
                if (hive.getState().isConnected()) hive.disconnect();
            }
        } finally {
            stop(app);
        }
    }

    private TrustManagerFactory createCertificate(Path path, String password) throws Exception {
        String executable = System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool";
        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", executable).toString(),
                "-genkeypair", "-alias", "broker", "-dname", "CN=localhost", "-keyalg", "EC",
                "-ext", "SAN=ip:127.0.0.1", "-validity", "2", "-storetype", "PKCS12",
                "-keystore", path.toString(), "-storepass", password).redirectErrorStream(true).start();
        assertTrue(process.waitFor(15, SECONDS));
        assertEquals(0, process.exitValue(), new String(process.getInputStream().readAllBytes()));
        var keys = KeyStore.getInstance(path.toFile(), password.toCharArray());
        var trustStore = KeyStore.getInstance("PKCS12");
        trustStore.load(null, null);
        trustStore.setCertificateEntry("broker", keys.getCertificate("broker"));
        var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(trustStore);
        return trust;
    }

    @Test void portConflictRollsBackEarlierListenerAndPreservesBorrowedLoop() throws Exception {
        var shared = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        try (var occupied = new ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            int first;
            try (var probe = new ServerSocket(0)) { first = probe.getLocalPort(); }
            var app = application(new MqttBrokerConfig(null, List.of(
                    new MqttBrokerConfig.Listener("127.0.0.1", first, false, null),
                    new MqttBrokerConfig.Listener(occupied.getInetAddress().getHostAddress(),
                            occupied.getLocalPort(), false, null)), null, null));
            app.setContextEventLoopGroup(shared);
            try {
                assertThrows(ExecutionException.class, () -> deploy(app));
                assertFalse(app.isAcceptingMqttTraffic());
                try (var probe = new ServerSocket()) {
                    probe.bind(new InetSocketAddress("127.0.0.1", first));
                }
            } finally {
                stop(app);
                stop(app);
            }
            assertEquals(42, shared.submit(() -> 42).get(5, SECONDS));
        } finally {
            shared.shutdownGracefully(0, 2, SECONDS).sync();
        }
    }

    @Test void fragmentedConnectAndCoalescedPingsThenReleasePort() throws Exception {
        var app = application(MqttBrokerConfig.of(new JsonObject("{\"listeners\":[{\"port\":0}]}")));
        int port;
        try {
            deploy(app);
            port = app.listenerAddresses().getFirst().getPort();
            try (var socket = new Socket("127.0.0.1", port)) {
                socket.setSoTimeout(5000);
                var output = socket.getOutputStream();
                output.write(0x10);
                output.flush();
                output.write(new byte[]{13, 0, 4, 'M','Q','T','T', 4, 2, 0, 0, 0, 1, 'a'});
                assertArrayEquals(new byte[]{32, 2, 0, 0}, socket.getInputStream().readNBytes(4));
                output.write(new byte[]{(byte) 0xc0, 0, (byte) 0xc0, 0});
                assertArrayEquals(new byte[]{(byte) 0xd0, 0, (byte) 0xd0, 0}, socket.getInputStream().readNBytes(4));
                stop(app);
                assertEquals(-1, socket.getInputStream().read());
            }
        } finally {
            stop(app);
        }
        try (var rebound = new ServerSocket()) {
            rebound.bind(new InetSocketAddress("127.0.0.1", port));
        }
    }

    @Test void unknownFeatureAndUnsupportedProfilesFailConfiguration() {
        for (var settings : List.of("{\"authentication\":\"devices\"}", "{\"protocols\":[\"5\"]}",
                "{\"store\":{\"type\":\"journal\"}}", "{\"listeners\":[]}", "{\"listeners\":[{\"port\":65536}]}")) {
            assertThrows(IllegalArgumentException.class, () -> MqttBrokerConfig.of(new JsonObject(settings)));
        }
    }

    @Test void rejectsTrafficBeforeConnectAndASecondConnect() throws Exception {
        var app = application(MqttBrokerConfig.of(new JsonObject("{\"listeners\":[{\"port\":0}]}")));
        try {
            deploy(app);
            int port = app.listenerAddresses().getFirst().getPort();
            try (var socket = new Socket("127.0.0.1", port)) {
                socket.setSoTimeout(5000);
                socket.getOutputStream().write(new byte[]{(byte) 0xc0, 0});
                assertEquals(-1, socket.getInputStream().read());
            }
            try (var socket = new Socket("127.0.0.1", port)) {
                socket.setSoTimeout(5000);
                byte[] connect = {16, 13, 0, 4, 'M','Q','T','T', 4, 2, 0, 0, 0, 1, 'a'};
                socket.getOutputStream().write(connect);
                assertArrayEquals(new byte[]{32, 2, 0, 0}, socket.getInputStream().readNBytes(4));
                socket.getOutputStream().write(connect);
                assertEquals(-1, socket.getInputStream().read());
            }
        } finally {
            stop(app);
        }
    }

    @Test void completedLifecycleCallbacksCanWaitForAnotherThreadToStop() throws Exception {
        var app = application(MqttBrokerConfig.of(new JsonObject("{\"listeners\":[{\"port\":0}]}")));
        try {
            deploy(app);
            var callback = new CompletableFuture<Void>();
            app.deploy(result -> {
                try {
                    assertTrue(result.succeeded());
                    assertFalse(Thread.holdsLock(app));
                    var other = new CompletableFuture<Void>();
                    Thread.startVirtualThread(() -> app.stopApplication(completion(other)));
                    other.get(5, SECONDS);
                    callback.complete(null);
                } catch (Throwable failure) {
                    callback.completeExceptionally(failure);
                }
            });
            callback.get(10, SECONDS);
            var stoppedInsideLock = new CompletableFuture<Boolean>();
            app.stopApplication(result -> stoppedInsideLock.complete(Thread.holdsLock(app)));
            assertFalse(stoppedInsideLock.get(5, SECONDS));
        } finally {
            stop(app);
        }
    }

    @Test void wideSubscriptionDropsOverBudgetPublicationAndDeliversTheNextOneToEveryClient() throws Exception {
        var app = application(MqttBrokerConfig.of(new JsonObject("""
                {"listeners":[{"port":0}],"limits":{"maxPacketBytes":4096,"maxPendingFanoutBytes":4096}}
                """)));
        var subscribers = new java.util.ArrayList<Socket>();
        try {
            deploy(app);
            int port = app.listenerAddresses().getFirst().getPort();
            for (int i = 0; i < 72; i++) {
                var socket = new Socket("127.0.0.1", port);
                subscribers.add(socket);
                socket.setSoTimeout(5000);
                var output = new java.io.DataOutputStream(socket.getOutputStream());
                String id = "subscriber-" + i;
                output.writeByte(16);
                output.writeByte(12 + id.length());
                output.writeUTF("MQTT");
                output.writeByte(4);
                output.writeByte(2);
                output.writeShort(0);
                output.writeUTF(id);
                assertArrayEquals(new byte[]{32, 2, 0, 0}, socket.getInputStream().readNBytes(4));
                output.write(new byte[]{(byte) 0x82, 6, 0, 1, 0, 1, 't', 0});
                assertArrayEquals(new byte[]{(byte) 0x90, 3, 0, 1, 0}, socket.getInputStream().readNBytes(5));
            }
            var publisher = Mqtt3Client.builder().serverHost("127.0.0.1").serverPort(port)
                    .identifier("fanout-publisher").buildBlocking();
            publisher.connect();
            try {
                publisher.publishWith().topic("t").qos(MqttQos.AT_MOST_ONCE).payload(new byte[128]).send();
                publisher.publishWith().topic("t").qos(MqttQos.AT_MOST_ONCE).payload(new byte[]{42}).send();
                for (var subscriber : subscribers) {
                    assertArrayEquals(new byte[]{48, 4, 0, 1, 't', 42}, subscriber.getInputStream().readNBytes(6));
                }
                assertEquals(1, app.droppedFanoutPublications());
            } finally {
                publisher.disconnect();
            }
        } finally {
            for (var subscriber : subscribers) subscriber.close();
            stop(app);
        }
    }

    @Test void qos1CapacityWithholdsPublisherAckUntilSubscriberFreesCredit() throws Exception {
        var app = application(MqttBrokerConfig.of(new JsonObject("""
                {"listeners":[{"port":0}],"limits":{"maxInflightPerSession":1}}
                """)));
        try {
            deploy(app);
            int port = app.listenerAddresses().getFirst().getPort();
            try (var subscriber = new MqttQos1ResumeTest.Peer(port)) {
                subscriber.connect("sub", false, false);
                subscriber.subscribe();
                byte[] first = {1};
                byte[] second = {2};
                try (var publisher = new MqttQos1ResumeTest.Peer(port)) {
                    publisher.connect("pub", true, false);
                    publisher.publishAndExpectAck(51, first);
                    int outgoingId = subscriber.expectPublish(false, first);
                    publisher.publish(52, second);
                    assertEquals(-1, publisher.in.read(), "full session closes publisher without PUBACK");
                    subscriber.puback(outgoingId);
                    subscriber.pingBarrier();
                }
                try (var publisher = new MqttQos1ResumeTest.Peer(port)) {
                    publisher.connect("pub", true, false);
                    publisher.publishAndExpectAck(52, second);
                    subscriber.puback(subscriber.expectPublish(false, second));
                    subscriber.pingBarrier();
                }
            }
        } finally {
            stop(app);
        }
    }

    @Test void cleanTakeoverDiscardsOldSubscriptionsAndPendingDelivery() throws Exception {
        var app = application(MqttBrokerConfig.of(new JsonObject("{\"listeners\":[{\"port\":0}]}")));
        try {
            deploy(app);
            int port = app.listenerAddresses().getFirst().getPort();
            try (var old = new MqttQos1ResumeTest.Peer(port); var publisher = new MqttQos1ResumeTest.Peer(port)) {
                old.connect("same-id", false, false);
                old.subscribe();
                publisher.connect("pub", true, false);
                publisher.publishAndExpectAck(51, new byte[]{1});
                old.expectPublish(false, new byte[]{1});
                try (var clean = new MqttQos1ResumeTest.Peer(port)) {
                    clean.connect("same-id", true, false);
                    assertEquals(-1, old.in.read(), "previous owner was disconnected");
                    publisher.publishAndExpectAck(52, new byte[]{2});
                    clean.pingBarrier();
                }
                try (var fresh = new MqttQos1ResumeTest.Peer(port)) {
                    fresh.connect("same-id", false, false);
                    fresh.pingBarrier();
                }
            }
        } finally {
            stop(app);
        }
    }

    static MqttBrokerApplication application(MqttBrokerConfig config) {
        var runtime = AppRookConfig.defaultConfig();
        runtime.setContextThreadCount(1);
        runtime.setWorkerThreadCount(1);
        var app = new MqttBrokerApplication("test-broker", runtime);
        app.setMqttBrokerConfig(config);
        return app;
    }

    static void deploy(MqttBrokerApplication app) throws Exception {
        var ready = new CompletableFuture<MqttBrokerApplication>();
        app.deploy(completion(ready));
        ready.get(10, SECONDS);
    }

    static void stop(MqttBrokerApplication app) throws Exception {
        var stopped = new CompletableFuture<Void>();
        app.stopApplication(completion(stopped));
        stopped.get(10, SECONDS);
    }

    private static <T> Handler<AsyncResult<T>> completion(CompletableFuture<T> result) {
        return outcome -> {
            if (outcome.succeeded()) result.complete(outcome.result());
            else result.completeExceptionally(outcome.cause());
        };
    }
}
