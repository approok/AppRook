package com.approok.core.telemetry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.approok.core.buffer.Buffer;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;

class WiTelemetryJsonTest {

	@Test
	void preservesNestedPayloadAndMetadataInTheBatchAndApiResponse() {
		var payload = new JsonObject()
				.put("details", new JsonObject().put("ready", true).put("note", null))
				.put("samples", new JsonArray()
						.add(new JsonObject().put("count", 7))
						.add(new JsonArray().add(4_294_967_296L).add(null))
						.add(new BigDecimal("12.34567890123456789"))
						.add("İstanbul"));
		var message = new WiTelemetryMessage().setId("orders.dispatch").setType(WiTelemetryType.HTTP)
				.setSourceNodeId("node-1").setSourceNodeName("orders").setTimestamp(1_800_000_000_000L)
				.setSeq(5).setPayload(payload);
		var batch = new WiTelemetryBatch().setBatchId("batch-1").setSourceNodeId("node-1")
				.setCreatedAt(1_800_000_000_050L).setMessages(List.of(message));

		var expectedMessage = new JsonObject("""
				{
				  "id": "orders.dispatch", "type": "HTTP", "sourceNodeId": "node-1", "sourceNodeName": "orders",
				  "timestamp": 1800000000000, "seq": 5,
				  "payload": {
				    "details": {"ready": true, "note": null},
				    "samples": [{"count": 7}, [4294967296, null], 12.34567890123456789, "İstanbul"]
				  }
				}
				""");

		Buffer wire = WiTelemetryJson.encodeBatch(batch);
		try {
			var jsonBatch = new JsonObject(wire.toString());
			assertEquals(expectedMessage.toMap(), jsonBatch.getJsonArray("messages").getJsonObject(0).toMap());

			var decoded = WiTelemetryJson.decodeBatch(wire);
			assertEquals(batch.getBatchId(), decoded.getBatchId());
			assertEquals(batch.getSourceNodeId(), decoded.getSourceNodeId());
			assertEquals(batch.getCreatedAt(), decoded.getCreatedAt());
			assertEquals(expectedMessage.getJsonObject("payload").toMap(),
					decoded.getMessages().getFirst().getPayload().toMap());
			var response = new JsonArray(WiTelemetryJson.encodeMessages(decoded.getMessages()));
			assertEquals(expectedMessage.toMap(), response.getJsonObject(0).toMap());
		} finally {
			wire.release();
		}
	}

	@Test
	void preservesNullAndEmptyPayloadsInTheSameBatch() {
		var messages = List.of(new WiTelemetryMessage(), new WiTelemetryMessage().setPayload(new JsonObject()));
		Buffer wire = WiTelemetryJson.encodeBatch(new WiTelemetryBatch().setMessages(messages));
		try {
			var decoded = WiTelemetryJson.decodeBatch(wire).getMessages();
			assertEquals(2, decoded.size());
			assertNull(decoded.get(0).getPayload());
			assertEquals(new JsonObject().toMap(), decoded.get(1).getPayload().toMap());
		} finally {
			wire.release();
		}
	}
}
