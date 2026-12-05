package com.approok.examples.mqtt;

import java.util.Arrays;
import java.util.UUID;

import com.approok.core.app.EventBusApplication;
import com.approok.core.async.Future;
import com.approok.core.async.Promise;
import com.approok.core.json.JsonObject;
import com.approok.examples.support.ExampleSupport;
import com.approok.mqtt.MqttClient;
import com.approok.mqtt.MqttConfig;
import com.approok.mqtt.MqttDelivery;
import com.approok.mqtt.MqttMessage;

/**
 * Demonstrates an MQTT 5 broker-side session by receiving a QoS 1 publication
 * sent while the subscriber was disconnected.
 */
public final class MqttPersistentSessionExample {

    private static final String CONFIG = "/examples/mqtt/persistent-session.json";
    private static final String HOST = "127.0.0.1";
    private static final String SUBSCRIPTION = "readingIn";
    private static final String PUBLISHER = "readingOut";
    private static final int SESSION_EXPIRY_SECONDS = 60;

    private MqttPersistentSessionExample() {
    }

    /**
     * Subscribes and disconnects, publishes one non-retained message from a separate
     * client, then rejoins with the original client ID to verify the queued delivery.
     *
     * @param args empty for bundled settings, or {@code -c --f <path>} for a JSON file
     * @throws Exception if configuration, an MQTT operation, verification or cleanup fails
     */
    public static void main(String[] args) throws Exception {
        int port = ExampleSupport.readConfig(CONFIG, args).getInteger("port", 1883);
        String eventId = UUID.randomUUID().toString();
        String subscriberId = "session-subscriber-" + eventId;
        String topic = "approok/examples/mqtt5-session/" + eventId;
        var message = MqttMessage.json(new JsonObject().put("eventId", eventId).put("celsius", 22.5));
        var context = new EventBusApplication("mqtt-persistent-session", ExampleSupport.appRookConfig());
        try (AutoCloseable stopContext = () -> ExampleSupport.shutdown(context)) {
            establishSession(context, port, subscriberId, topic);
            System.out.println("MQTT 5 subscriber disconnected with its session intact.");
            publishWhileOffline(context, port, eventId, topic, message);
            verifyResumedDelivery(context, port, subscriberId, topic, message);
        }
        System.out.println("MQTT 5 persistent session verified: the offline QoS 1 message arrived after reconnect.");
    }

    private static void establishSession(EventBusApplication context, int port, String clientId, String topic)
            throws Exception {
        var subscriber = MqttClient.create(context, subscriberConfig(port, clientId, topic, true));
        try (AutoCloseable disconnect = () -> ExampleSupport.await(subscriber.closeAsync())) {
            var subscribed = subscriber.subscribe(SUBSCRIPTION, delivery -> Future.succeededFuture());
            ExampleSupport.await(subscriber.start());
            ExampleSupport.await(subscribed);
            // Closing after SUBACK preserves the broker's subscription until the session expires.
        }
    }

    private static void publishWhileOffline(EventBusApplication context, int port, String eventId, String topic,
            MqttMessage message) throws Exception {
        var route = new JsonObject().put("topic", topic).put("qos", 1).put("retain", false);
        var config = MqttConfig.of(connection(port, "session-publisher-" + eventId)
                .put("publishers", new JsonObject().put(PUBLISHER, route)));
        var publisher = MqttClient.create(context, config);
        try (AutoCloseable closePublisher = () -> ExampleSupport.await(publisher.closeAsync())) {
            ExampleSupport.await(publisher.start());
            var receipt = ExampleSupport.await(publisher.publish(PUBLISHER, message));
            if (!topic.equals(receipt.topic()) || receipt.qos() != 1 || !receipt.brokerConfirmed()
                    || receipt.reasonCode().isEmpty()) {
                throw new IllegalStateException("Expected a QoS 1 MQTT 5 PUBACK for the offline publication");
            }
            System.out.printf("Broker confirmed the offline publication with MQTT 5 PUBACK 0x%02X.%n",
                    receipt.reasonCode().getAsInt());
        }
    }

    private static void verifyResumedDelivery(EventBusApplication context, int port, String clientId, String topic,
            MqttMessage message) throws Exception {
        var resumed = MqttClient.create(context, subscriberConfig(port, clientId, topic, false));
        var received = Promise.<MqttDelivery>promise();
        try (AutoCloseable closeSubscriber = () -> ExampleSupport.await(resumed.closeAsync())) {
            // The queued PUBLISH can arrive as soon as the broker resumes the session.
            var subscribed = resumed.subscribe(SUBSCRIPTION, delivery -> {
                received.tryComplete(delivery);
                return Future.succeededFuture();
            });
            ExampleSupport.await(resumed.start());
            var subscription = ExampleSupport.await(subscribed);
            try (AutoCloseable unsubscribe = () -> ExampleSupport.await(subscription.cancel())) {
                var delivery = ExampleSupport.await(received.future());
                if (!topic.equals(delivery.topic()) || delivery.qos() != 1 || delivery.retained()
                        || !Arrays.equals(message.payload(), delivery.payload())) {
                    throw new IllegalStateException("Expected the original non-retained QoS 1 message after reconnect");
                }
                System.out.println("Resumed subscriber verified the topic and original payload bytes on " + topic);
            }
        }
    }

    private static MqttConfig subscriberConfig(int port, String clientId, String topic, boolean cleanStart) {
        var session = new JsonObject().put("cleanStart", cleanStart).put("sessionExpirySeconds", SESSION_EXPIRY_SECONDS);
        var subscription = new JsonObject().put("topicFilter", topic).put("qos", 1);
        return MqttConfig.of(connection(port, clientId).put("session", session)
                .put("subscriptions", new JsonObject().put(SUBSCRIPTION, subscription)));
    }

    private static JsonObject connection(int port, String clientId) {
        return new JsonObject().put("protocolVersion", "5").put("host", HOST)
                .put("port", port).put("clientId", clientId);
    }
}
