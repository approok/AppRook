package com.approok.examples.mqtt;

import java.util.Arrays;

import com.approok.core.app.EventBusApplication;
import com.approok.core.async.Future;
import com.approok.core.async.Promise;
import com.approok.core.json.JsonObject;
import com.approok.examples.support.ExampleSupport;
import com.approok.mqtt.MqttClient;
import com.approok.mqtt.MqttConfig;
import com.approok.mqtt.MqttDelivery;
import com.approok.mqtt.MqttMessage;
import com.approok.mqtt.broker.MqttBrokerApplication;
import com.approok.mqtt.broker.MqttBrokerConfig;

/** Exchanges a JSON sensor reading between two AppRook MQTT clients through the embedded broker. */
public final class MqttBrokerExample {

    private static final String CONFIG = "/examples/mqtt/loopback-sensor.json";

    private MqttBrokerExample() {
    }

    /**
     * Starts a loopback MQTT 3.1.1 broker, waits for a subscription and verifies a QoS 0 delivery.
     *
     * @param args empty to use the bundled settings, or {@code -c --f <path>} for a JSON file
     * @throws Exception if the broker, clients, delivery or shutdown fails
     */
    public static void main(String[] args) throws Exception {
        var settings = ExampleSupport.readConfig(CONFIG, args);
        var brokerConfig = MqttBrokerConfig.of(settings.getJsonObject("broker"));
        if (brokerConfig.listeners().size() != 1 || !"127.0.0.1".equals(brokerConfig.listeners().getFirst().host())
                || brokerConfig.listeners().getFirst().tls() != null) {
            throw new IllegalArgumentException("Configure one plain MQTT listener on 127.0.0.1 for this example");
        }
        var broker = new MqttBrokerApplication("sensor-broker", ExampleSupport.runtimeConfig());
        broker.setMqttBrokerConfig(brokerConfig);
        try (AutoCloseable stopBroker = () -> ExampleSupport.<Void>await(broker::stopApplication)) {
            ExampleSupport.deploy(broker);
            int port = broker.listenerAddresses().getFirst().getPort();
            exchange(settings.getJsonObject("client"), port);
        }
    }

    private static void exchange(JsonObject clientSettings, int port) throws Exception {
        var subscriberConfig = clientConfig(clientSettings, port, "sensor-subscriber");
        var publisherConfig = clientConfig(clientSettings, port, "sensor-publisher");
        var context = new EventBusApplication("sensor-clients", ExampleSupport.runtimeConfig());
        try (AutoCloseable stopContext = () -> ExampleSupport.shutdown(context)) {
            var subscriber = MqttClient.create(context, subscriberConfig);
            try (AutoCloseable closeSubscriber = () -> ExampleSupport.await(subscriber.closeAsync())) {
                var publisher = MqttClient.create(context, publisherConfig);
                try (AutoCloseable closePublisher = () -> ExampleSupport.await(publisher.closeAsync())) {
                    publishReading(subscriber, publisher, publisherConfig.publishers().get("temperatureOut").topic());
                }
            }
        }
    }

    private static MqttConfig clientConfig(JsonObject settings, int port, String id) {
        return MqttConfig.of(new JsonObject(settings.encode())
                .put("host", "127.0.0.1").put("port", port).put("clientId", id));
    }

    private static void publishReading(MqttClient subscriber, MqttClient publisher, String topic) throws Exception {
        var received = Promise.<MqttDelivery>promise();
        var subscribed = subscriber.subscribe("temperatureIn", delivery -> {
            received.tryComplete(delivery);
            return Future.succeededFuture();
        });
        ExampleSupport.await(subscriber.start());
        var subscription = ExampleSupport.await(subscribed);
        ExampleSupport.await(publisher.start());

        var reading = MqttMessage.json(new JsonObject().put("sensorId", "sensor-07").put("celsius", 22.5));
        var receipt = ExampleSupport.await(publisher.publish("temperatureOut", reading));
        if (!topic.equals(receipt.topic()) || receipt.qos() != 0 || receipt.brokerConfirmed()) {
            throw new IllegalStateException("Expected a QoS 0 send receipt for " + topic + ", received " + receipt);
        }
        var delivery = ExampleSupport.await(received.future());
        if (!topic.equals(delivery.topic()) || delivery.qos() != 0) {
            throw new IllegalStateException("Expected QoS 0 on " + topic + ", received QoS "
                    + delivery.qos() + " on " + delivery.topic());
        }
        if (!Arrays.equals(reading.payload(), delivery.payload())) {
            throw new IllegalStateException("The delivered JSON bytes differ from the published sensor reading");
        }
        ExampleSupport.await(subscription.cancel());
        System.out.println("MQTT subscriber verified " + delivery.topic() + " " + delivery.json().encode());
    }
}
