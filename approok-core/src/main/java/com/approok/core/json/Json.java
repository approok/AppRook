package com.approok.core.json;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.approok.core.buffer.Buffer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.Objects;


/**
 * Encodes and decodes JSON with Jackson. Use {@link #decodeValue(String, Class)} to
 * map text to a Java type and {@link #decodeValue(Buffer, Class)} for a buffer. Handle
 * {@link JsonDecodeException} for invalid input and {@link JsonEncodeException} for an
 * encoding failure.
 *
 * {@snippet :
 * import com.approok.core.json.Json;
 *
 * record Item(String name, int quantity) {}
 * String encoded = Json.encode(new Item("notebook", 2));
 * Item decoded = Json.decodeValue(encoded, Item.class);
 * }
 */
public class Json {

	/** Creates a helper for encoding and decoding JSON. */
	public Json() {
	}

	/**
	 * Encode a POJO to JSON using the underlying {@link ObjectMapper}
	 *
	 * @param obj the value to encode
	 * @return a Buffer containing the JSON representation of the given POJO.
	 * @throws JsonEncodeException if a property cannot be encoded.
	 */
	public static Buffer encodeToBuffer(Object obj) throws JsonEncodeException {

		try {
			ObjectMapper mapper = new ObjectMapper();
			mapper.configure(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS, true);
			ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
			mapper.writeValue(outputStream, obj);
			outputStream.close();
			return Buffer.buffer(outputStream.toByteArray());

		} catch (Exception e) {
			throw new JsonEncodeException(e.getMessage(), e);
		}

	}

	/**
	 * Streams JSON to a bounded byte array. The encoder stops when a write would exceed the limit.
	 * @param object value to encode
	 * @param maxBytes positive maximum UTF-8 JSON size
	 * @return the encoded JSON bytes
	 * @throws JsonEncodeException if encoding fails or exceeds the byte limit
	 */
	public static byte[] encodeToBytes(Object object, int maxBytes) {
		if (maxBytes <= 0) throw new IllegalArgumentException("maxBytes must be positive");
		var output = new BoundedJsonOutput(maxBytes);
		try {
			new ObjectMapper().writeValue(output, object);
		} catch (Exception e) {
			if (!output.limitExceeded) throw new JsonEncodeException(e.getMessage(), e);
		}
		if (output.limitExceeded)
			throw new JsonEncodeException("JSON value exceeds the " + maxBytes + "-byte limit");
		return output.toByteArray();
	}

	private static final class BoundedJsonOutput extends OutputStream {
		private byte[] bytes;
		private final int maxBytes;
		private int size;
		private boolean limitExceeded;

		private BoundedJsonOutput(int maxBytes) {
			this.maxBytes = maxBytes;
			bytes = new byte[Math.min(maxBytes, 4096)];
		}

		@Override public void write(int value) throws IOException {
			requireCapacity(1);
			bytes[size++] = (byte) value;
		}

		@Override public void write(byte[] value, int offset, int length) throws IOException {
			Objects.checkFromIndexSize(offset, length, value.length);
			requireCapacity(length);
			System.arraycopy(value, offset, bytes, size, length);
			size += length;
		}

		private void requireCapacity(int length) throws IOException {
			if (limitExceeded || length > maxBytes - size) {
				limitExceeded = true;
				throw new IOException("JSON output limit exceeded");
			}
			int required = size + length;
			if (required > bytes.length) {
				int grown = (int) Math.min(maxBytes, 2L * bytes.length);
				bytes = Arrays.copyOf(bytes, Math.max(required, grown));
			}
		}

		private byte[] toByteArray() { return size == bytes.length ? bytes : Arrays.copyOf(bytes, size); }
	}

	/**
	 * Encode a POJO to JSON using the underlying {@link ObjectMapper}
	 *
	 * @param object as a POJO
	 * @return a String containing the JSON representation of the given POJO.
	 * @throws JsonEncodeException if a property cannot be encoded.
	 */
	public static String encode(Object object) throws JsonEncodeException {

		try {
			ObjectMapper mapper = new ObjectMapper();
			mapper.configure(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS, true);
			return mapper.writeValueAsString(object);
		} catch (Exception e) {
			throw new JsonEncodeException(e.getMessage(), e);
		}
	}

	/**
	 * Encode a POJO to JSON with pretty indentation, using the underlying
	 * {@link ObjectMapper}
	 *
	 * @param object as a POJO
	 * @return a String containing the JSON representation as the pretty format of
	 *         the given POJO.
	 * @throws JsonEncodeException if a property cannot be encoded.
	 */
	public static String encodePrettily(Object object) throws JsonEncodeException {

		try {
			ObjectMapper mapper = new ObjectMapper();
			mapper.configure(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS, true);
			return mapper.writerWithDefaultPrettyPrinter().writeValueAsString(object);
		} catch (Exception e) {
			throw new JsonEncodeException(e.getMessage(), e);
		}

	}

	/**
	 * Decodes JSON text to the requested type. Properties unknown to the target are ignored.
	 *
	 * @param val non-null JSON text
	 * @param clazz target Java class
	 * @param <T> target type
	 * @return decoded object, which may be {@code null} for JSON null
	 * @throws JsonDecodeException if parsing or mapping fails
	 */
	public static <T> T decodeValue(String val, Class<T> clazz) throws JsonDecodeException {
		try {
			ObjectMapper mapper = new ObjectMapper();
			mapper.configure(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS, true);
			mapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
			return mapper.readValue(val, clazz);
		} catch (Exception e) {
			throw new JsonDecodeException(e.getMessage(), e);
		}
	}

	/**
	 * Decodes JSON from the buffer's bytes. Properties unknown to the target are ignored.
	 * The caller retains ownership of the buffer.
	 *
	 * @param val non-null buffer containing JSON
	 * @param clazz target Java class
	 * @param <T> target type
	 * @return decoded object, which may be {@code null} for JSON null
	 * @throws JsonDecodeException if reading, parsing or mapping fails
	 */
	public static <T> T decodeValue(Buffer val, Class<T> clazz) throws JsonDecodeException {
		try {
			ObjectMapper mapper = new ObjectMapper();
			mapper.configure(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS, true);
			mapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
			return mapper.readValue(val.getBytes(), clazz);
		} catch (Exception e) {
			throw new JsonDecodeException(e.getMessage(), e);
		}
	}

}
