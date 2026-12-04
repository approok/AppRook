package com.approok.mqtt;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import com.approok.core.json.JsonObject;

final class MqttConfigTest {
    @Test
    void readsBothSessionProfilesFromJson() throws Exception {
        var v3 = MqttConfig.of(MqttSensorExample.configuration("3.1.1"));
        var v5 = MqttConfig.of(MqttSensorExample.configuration("5"));
        assertEquals(MqttConfig.Protocol.MQTT_3_1_1, v3.protocolVersion());
        assertEquals(MqttConfig.Protocol.MQTT_5, v5.protocolVersion());
        assertFalse(v3.session().clean());
        assertEquals(3600, v5.session().expirySeconds());
        assertEquals("plant/+/temperature", v5.subscriptions().get("temperatureIn").topicFilter());
        assertEquals(1, v3.publishers().get("temperatureOut").qos());
    }

    @Test
    void rejectsInvalidRouteAndSessionSettings() {
        assertThrows(IllegalArgumentException.class, () -> new MqttConfig.Publisher("in/+", 1, false));
        assertThrows(IllegalArgumentException.class, () -> new MqttConfig.Subscription("in/#/wrong", 1));
        assertThrows(IllegalArgumentException.class, () -> new MqttConfig.Subscription("in", 2));
        assertThrows(IllegalArgumentException.class, () -> MqttConfig.of(new JsonObject("""
                {"protocolVersion":"3.1.1","host":"localhost","clientId":"demo","session":{"cleanStart":false}}
                """)));
        assertThrows(IllegalArgumentException.class, () -> MqttConfig.of(new JsonObject("""
                {"host":"localhost","clientId":"demo","limits":{"maxPendingPublishes":1.5}}
                """)));
    }

    @Test
    void credentialsAndPayloadAreSafeToInspect() {
        var config = MqttConfig.of(new JsonObject("""
                {"host":"localhost","clientId":"demo","username":"device","password":"test-secret"}
                """));
        assertFalse(config.toString().contains("test-secret"));
        byte[] bytes = {1};
        var message = MqttMessage.bytes(bytes);
        bytes[0] = 2;
        byte[] copy = message.payload();
        copy[0] = 3;
        assertArrayEquals(new byte[]{1}, message.payload());
    }
}
