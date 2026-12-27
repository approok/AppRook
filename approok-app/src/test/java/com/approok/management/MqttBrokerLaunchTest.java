package com.approok.management;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import com.approok.app.AbstractApplication;
import com.approok.app.ApplicationBuilder;
import com.approok.app.ApplicationInitializer;
import com.approok.core.app.AppRookApplication;
import com.approok.core.app.WiApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonObject;
import com.approok.core.type.NodeType;
import com.approok.mqtt.broker.MqttBrokerApplication;
import com.approok.mqtt.broker.MqttBrokerConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MqttBrokerLaunchTest {
    private static final String SETTINGS = """
            {"protocols":["3.1.1"],"listeners":[{"host":"127.0.0.1","port":0}],"store":{"type":"memory"}}
            """;

    public static class Launch extends AbstractApplication {
        static CompletableFuture<WiApplication> deployment;
        @Override public void deployed(WiApplication app) { deployment.complete(app); }
        @Override public void onBuildException(Throwable failure) { deployment.completeExceptionally(failure); }
        @Override public void stop(Handler<AsyncResult<Void>> done) { getApplication().stopApplication(done); }
    }

    @Test void fileLauncherAndJavaBuilderDeployTheSameType(@TempDir Path directory) throws Exception {
        var config = directory.resolve("mqtt.json");
        Files.writeString(config, """
                {"type":"MqttBrokerApp","name":"json-broker","mqttBrokerConfig":%s}
                """.formatted(SETTINGS));
        Launch.deployment = new CompletableFuture<>();
        AbstractApplication.init(Launch.class, new String[]{"-c", "--f", config.toString()});
        var fromFile = assertInstanceOf(MqttBrokerApplication.class, Launch.deployment.get(10, SECONDS));
        try {
            assertEquals(NodeType.MqttBrokerApp, fromFile.nodeType());
            assertSame(NodeType.MqttBrokerApp, NodeType.of(fromFile.nodeType().value));
            var member = new ClusterInspection(fromFile).topology().getJsonArray("nodes").getJsonObject(0);
            assertEquals("MqttBrokerApp", member.getString("role"));
            assertEquals(fromFile.id(), member.getString("nodeId"));
            var advertised = new HashMap<String, Object>();
            fromFile.initAttributes(advertised);
            assertEquals(Boolean.TRUE, advertised.get("hasMqttEndPoint"));
            assertTrue(fromFile.isAcceptingMqttTraffic());
            assertTrue(fromFile.listenerAddresses().getFirst().getPort() > 0);
            var built = new CompletableFuture<MqttBrokerApplication>();
            ApplicationBuilder.standart().name("java-broker")
                    .setMqttBrokerConfig(MqttBrokerConfig.of(new JsonObject(SETTINGS)))
                    .build(MqttBrokerApplication.class, outcome -> complete(built, outcome));
            var fromJava = built.get(5, SECONDS);
            try {
                var deployed = new CompletableFuture<AppRookApplication>();
                fromJava.<AppRookApplication>deploy(outcome -> complete(deployed, outcome));
                assertSame(fromJava, deployed.get(10, SECONDS));
                assertEquals(fromFile.getMqttBrokerConfig(), fromJava.getMqttBrokerConfig());
                assertTrue(fromJava.isAcceptingMqttTraffic());
                assertNotEquals(fromFile.listenerAddresses(), fromJava.listenerAddresses());
            } finally {
                stop(fromJava);
            }
            assertTrue(fromFile.isAcceptingMqttTraffic());
        } finally {
            stop(fromFile);
        }
    }

    @Test void expandsEnvironmentOnlyInsideMqttListenerObjects() throws Exception {
        var unresolved = "$ENV(APPROOK_MQTT_TEST_" + UUID.randomUUID().toString().replace("-", "") + ")";
        var variable = System.getenv().entrySet().stream().filter(e -> !e.getValue().isBlank()).findFirst().orElseThrow();
        var json = new JsonObject("""
                {
                  "mqttBrokerConfig":{"listeners":[{"tls":{"keyStorePassword":"$ENV(%s)"}}]},
                  "application":{"entries":[{"placeholder":"%s"}]}
                }
                """.formatted(variable.getKey(), unresolved));
        var initializer = new ApplicationInitializer();
        initializer.setConfig(json);
        var listener = json.getJsonObject("mqttBrokerConfig").getJsonArray("listeners").getJsonObject(0);
        assertTrue(variable.getValue().equals(listener.getJsonObject("tls").getString("keyStorePassword")));
        var legacyEntry = json.getJsonObject("application").getJsonArray("entries").getJsonObject(0);
        assertEquals(unresolved, legacyEntry.getString("placeholder"));
    }

    private static void stop(AppRookApplication app) throws Exception {
        var stopped = new CompletableFuture<Void>();
        app.stopApplication(outcome -> complete(stopped, outcome));
        stopped.get(10, SECONDS);
    }

    private static <T> void complete(CompletableFuture<T> target, AsyncResult<T> outcome) {
        if (outcome.succeeded()) target.complete(outcome.result());
        else target.completeExceptionally(outcome.cause());
    }
}
