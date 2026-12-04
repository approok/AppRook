package com.approok.mqtt;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;

import java.io.IOException;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.Future;
import com.approok.core.json.JsonObject;

public final class MqttSensorExample {
    private MqttSensorExample() {}

    public static void main(String[] args) throws Exception {
        String version = args.length == 0 ? "5" : args[0];
        String host = args.length > 1 ? args[1] : "localhost";
        int port = args.length > 2 ? Integer.parseInt(args[2]) : 1883;
        var config = configuration(version).put("host", host).put("port", port);
        var app = application();
        try {
            var reading = run(app, MqttConfig.of(config));
            System.out.println("MQTT " + version + " PUBACK and subscription delivery " + reading.encode());
        } finally {
            stop(app);
        }
    }

    static JsonObject configuration(String version) throws IOException {
        String file = switch (version) {
            case "3.1.1" -> "/mqtt/sensor-mqtt311.json";
            case "5" -> "/mqtt/sensor-mqtt5.json";
            default -> throw new IllegalArgumentException("Select MQTT 3.1.1 or 5");
        };
        try (var input = Objects.requireNonNull(MqttSensorExample.class.getResourceAsStream(file), file)) {
            return new JsonObject(new String(input.readAllBytes(), UTF_8)).getJsonObject("mqtt");
        }
    }

    static JsonObject run(EventBusApplication app, MqttConfig config) throws Exception {
        String eventId = UUID.randomUUID().toString();
        var received = new CompletableFuture<JsonObject>();
        var client = MqttClient.create(app, config);
        try {
            var subscription = client.subscribe("temperatureIn", delivery -> {
                var reading = delivery.json();
                if (eventId.equals(reading.getString("eventId"))) {
                    received.complete(reading);
                }
                return Future.succeededFuture();
            });
            await(client.start());
            var active = await(subscription);
            var receipt = await(client.publish("temperatureOut", MqttMessage.json(new JsonObject()
                    .put("eventId", eventId).put("sensorId", "sensor-07").put("celsius", 22.5))));
            if (!receipt.brokerConfirmed()) {
                throw new IllegalStateException("The sensor example requires QoS 1");
            }
            var reading = received.get(8, SECONDS);
            await(active.cancel());
            return reading;
        } finally {
            await(client.closeAsync());
        }
    }

    static EventBusApplication application() {
        var settings = AppRookConfig.defaultConfig();
        settings.setContextThreadCount(1);
        settings.setWorkerThreadCount(2);
        return new EventBusApplication("mqtt-sensor-example", settings);
    }

    static void stop(EventBusApplication app) throws Exception {
        var context = app.getContextEventLoopGroup().shutdownGracefully(0, 5, SECONDS);
        var worker = app.getWorkerEventLoopGroup().shutdownGracefully(0, 5, SECONDS);
        context.get(5, SECONDS);
        worker.get(5, SECONDS);
    }

    static <T> T await(Future<T> future) throws Exception {
        var stage = new CompletableFuture<T>();
        future.onComplete(result -> {
            if (result.succeeded()) {
                stage.complete(result.result());
            } else {
                stage.completeExceptionally(result.cause());
            }
        });
        return stage.get(8, SECONDS);
    }
}
