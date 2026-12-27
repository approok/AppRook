package com.approok.core.telemetry;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import com.approok.core.buffer.Buffer;
import com.approok.core.json.JsonDecodeException;
import com.approok.core.json.JsonEncodeException;
import com.approok.core.json.JsonObject;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.type.TypeFactory;

/** JSON representation shared by telemetry batches and the recent-records response. */
public final class WiTelemetryJson {

	private static final JavaType PAYLOAD_TYPE = TypeFactory.defaultInstance()
			.constructMapType(Map.class, String.class, Object.class);
	private static final ObjectMapper MAPPER = new ObjectMapper()
			.enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
			.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
			.registerModule(new SimpleModule()
					.addSerializer(JsonObject.class, new JsonSerializer<JsonObject>() {
						@Override
						public void serialize(JsonObject value, JsonGenerator generator, SerializerProvider provider)
								throws IOException {
							provider.defaultSerializeValue(value.toMap(), generator);
						}
					})
					.addDeserializer(JsonObject.class, new JsonDeserializer<JsonObject>() {
						@Override
						public JsonObject deserialize(JsonParser parser, DeserializationContext context)
								throws IOException {
							Map<String, Object> fields = context.readValue(parser, PAYLOAD_TYPE);
							return new JsonObject(fields);
						}
					}));

	private WiTelemetryJson() {
	}

	/**
	 * Encodes a batch as UTF-8 JSON for EventBus delivery.
	 *
	 * @param batch the batch of records to encode or submit
	 * @return the encoded batch as an AppRook buffer
	 */
	public static Buffer encodeBatch(WiTelemetryBatch batch) {
		try {
			return Buffer.buffer(MAPPER.writeValueAsBytes(batch));
		} catch (JsonProcessingException e) {
			throw new JsonEncodeException(e.getMessage(), e);
		}
	}

	/**
	 * Returns the length of one encoded record in UTF-8, excluding batch or array framing.
	 *
	 * @param message the message carrying the operation's data
	 * @return the encoded UTF-8 size of this record
	 */
	public static int recordSizeBytes(WiTelemetryMessage message) {
		try {
			return MAPPER.writeValueAsBytes(message).length;
		} catch (JsonProcessingException e) {
			throw new JsonEncodeException(e.getMessage(), e);
		}
	}

	static JsonObject snapshotPayload(JsonObject payload) {
		if (payload == null) return null;
		try {
			return MAPPER.readValue(MAPPER.writeValueAsBytes(payload), JsonObject.class);
		} catch (IOException e) {
			throw new JsonEncodeException(e.getMessage(), e);
		}
	}

	/**
	 * Decodes a batch, leaving ownership of the buffer with the caller.
	 *
	 * @param body the encoded body
	 * @return the batch decoded from the buffer
	 */
	public static WiTelemetryBatch decodeBatch(Buffer body) {
		return decodeBatch(body, WiTelemetryBatch.class);
	}

	static <T extends WiTelemetryBatch> T decodeBatch(Buffer body, Class<T> type) {
		try {
			return MAPPER.readValue(body.getBytes(), type);
		} catch (IOException e) {
			throw new JsonDecodeException(e.getMessage(), e);
		}
	}

	/**
	 * Encodes telemetry records in the supplied order as a JSON array.
	 *
	 * @param messages the messages included in this batch
	 * @return the messages encoded as a JSON array
	 */
	public static String encodeMessages(List<WiTelemetryMessage> messages) {
		return encodeMessageList(messages);
	}

	static String encodeMessageList(List<? extends WiTelemetryMessage> messages) {
		try {
			return MAPPER.writeValueAsString(messages);
		} catch (JsonProcessingException e) {
			throw new JsonEncodeException(e.getMessage(), e);
		}
	}
}
