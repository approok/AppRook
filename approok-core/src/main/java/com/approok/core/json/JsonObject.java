package com.approok.core.json;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.approok.core.buffer.Buffer;
import com.approok.core.doc.CompactDocument;

import java.io.Serializable;
import java.text.NumberFormat;
import java.text.ParseException;
import java.time.Instant;
import java.util.*;
import java.util.Map.Entry;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * Mutable string-keyed object with typed field access. Use {@link #containsKey(String)}
 * to distinguish an absent key from a stored null. Index-based access follows the
 * backing map's iteration order. When sharing the backing map, coordinate mutations
 * with all users of the wrapper.
 */
public class JsonObject implements Iterable<Map.Entry<String, Object>>, Serializable {

	private static final long serialVersionUID = 1L;
	/** Map. */
	protected Map<String, Object> map;

	/** Creates an empty object with insertion-ordered keys. */
	public JsonObject() {
		this.map = new LinkedHashMap<>();
	}

	/**
	 * Parses a JSON object. Use object text such as {@code "{}"}.
	 * @param json JSON text
	 * @throws JsonDecodeException if parsing fails
	 */
	@SuppressWarnings("unchecked")
	public JsonObject(String json) {
		try {
			ObjectMapper mapper = new ObjectMapper();
			mapper.configure(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS, true);
			this.map = mapper.readValue(json, Map.class);
		} catch (Exception e) {
			throw new JsonDecodeException(e.getMessage());
		}
	}

	/**
	 * Wraps an existing map without copying it.
	 * @param map backing map shared with the caller
	 */
	public JsonObject(Map<String, Object> map) {
		this.map = map;
	}

	/**
	 * Copies the top-level mappings in iteration order. Field values remain shared.
	 * @param map source object fields
	 * @return a new object
	 */
	public static JsonObject fromMap(Map<String, ?> map) {
		JsonObject jsonObject = new JsonObject();
		for (Entry<String, ?> entry : map.entrySet()) {
			jsonObject.map.put(entry.getKey(), entry.getValue());
		}
		return jsonObject;
	}

	/**
	 * Parses a buffer's text as a JSON object. A parse failure is printed and can leave the
	 * object without a backing map. Use the string constructor to receive a decoding exception.
	 * @param buffer buffer exposing JSON text
	 */
	@SuppressWarnings("unchecked")
	public JsonObject(Buffer buffer) {
		try {
			ObjectMapper mapper = new ObjectMapper();
			mapper.configure(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS, true);
			this.map = mapper.readValue(buffer.toString(), Map.class);
		} catch (Exception e) {
			e.printStackTrace();
		}
	}

	/**
	 * Removes the mapping for the supplied field name.
	 *
	 * @param filedName field name to remove
	 * @return the previous value, or {@code null} if absent or mapped to null
	 */
	public Object remove(String filedName) {
		return map.remove(filedName);
	}

	/**
	 * Serializes this JSON object into an AppRook buffer.
	 *
	 * @return buffer containing the serialized data
	 */
	public Buffer toBuffer() {
		return Buffer.buffer(encode());
	}

	/** {@return the backing map, with changes immediately visible through the wrapper} */
	public Map<String, Object> toMap() {
		return map;
	}

	/**
	 * Tests whether the requested key is present.
	 *
	 * @param key lookup key
	 * @return whether the requested key is present
	 */
	public boolean containsKey(String key) {
		return map.containsKey(key);
	}

	/**
	 * Encodes the supplied value for this JSON object.
	 *
	 * @return the encode result
	 */
	public String encode() {

		try {
			StringBuilder encodeBuilder = new StringBuilder();
			encodeBuilder.append("{");
			ObjectMapper mapper = new ObjectMapper();
			mapper.configure(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS, true);
			int i = 0;

			for (Entry<String, Object> item : map.entrySet()) {
				encodeBuilder.append("\"").append(item.getKey()).append("\":");

				encodeBuilder.append(encodeObject(mapper, item.getValue()));
				i++;
				if (i < map.size()) {
					encodeBuilder.append(", ");
				}
			}
			encodeBuilder.append("}");

			return encodeBuilder.toString();

		} catch (Exception e) {
			throw new JsonEncodeException(e.getMessage());
		}
	}

	/**
	 * Encodes the supplied value for this JSON object.
	 *
	 * @param mapper mapper for this operation
	 * @param object value to process
	 * @return the encode object result
	 */
	public static String encodeObject(ObjectMapper mapper, Object object) {
		try {
			StringBuilder encodeBuilder = new StringBuilder();

			if (object instanceof JsonArray) {
				object = ((JsonArray) object).mList;
			}

			if (object instanceof JsonObject) {
				encodeBuilder.append(((JsonObject) object).encode());
			} else if (object instanceof List) {
				int i = 0;
				encodeBuilder.append("[");
				for (Object ce : (List<?>) object) {
					encodeBuilder.append(encodeObject(mapper, ce));
					i++;
					if (i < ((List<?>) object).size()) {
						encodeBuilder.append(", ");
					}
				}
				encodeBuilder.append("]");
			} else if (object instanceof LinkedHashMap) {
				encodeBuilder.append(new JsonObject((Map<String, Object>) object).encode());
			} else if (object instanceof byte[]) {
				encodeBuilder.append(Buffer.buffer((byte[]) object));
			} else if (object instanceof CompactDocument cd) {
				object = cd.toJsonObject();
			} else {
				try {
					encodeBuilder.append(mapper.writeValueAsString(object));
				} catch (Exception e) {
					try {
						encodeBuilder.append(mapper.writeValueAsString(object.toString()));
					} catch (Exception e2) {
						throw e2;
					}
				}

			}

			return encodeBuilder.toString();
		} catch (Exception e) {
			throw new JsonEncodeException(e.getMessage());
		}

	}

	/** {@return a list of the current keys in backing-map iteration order} */
	public List<String> fieldNames() {
		return Arrays.asList(map.keySet().toArray(new String[0]));
	}

	/**
	 * Returns the buffer.
	 *
	 * @param fieldName field name for this operation
	 * @return the buffer
	 */
	public Buffer getBuffer(String fieldName) {
		return map.get(fieldName) == null ? null : (Buffer) map.get(fieldName);
	}

	/**
	 * Returns the buffer.
	 *
	 * @param fieldIndex field index for this operation
	 * @return the buffer
	 */
	public Buffer getBuffer(int fieldIndex) {
		return getBuffer(getFieldByIndex(fieldIndex));
	}

	/**
	 * Returns the string.
	 *
	 * @param fieldName field name for this operation
	 * @return the string
	 */
	public String getString(String fieldName) {
		return map.get(fieldName) == null ? null : map.get(fieldName).toString();
	}

	/**
	 * Returns the string.
	 *
	 * @param fieldIndex field index for this operation
	 * @return the string
	 */
	public String getString(int fieldIndex) {
		return getString(getFieldByIndex(fieldIndex));
	}

	/**
	 * Returns the string.
	 *
	 * @param fieldName field name for this operation
	 * @param defaultVal default value for this operation
	 * @return the string
	 */
	public String getString(String fieldName, String defaultVal) {
		return map.get(fieldName) == null ? defaultVal : map.get(fieldName).toString();
	}

	/**
	 * Recognizes {@code 1}, {@code 0}, {@code true} and {@code false}, ignoring case for words.
	 * @param fieldName field to read
	 * @return the boolean value, or false if the field is absent or null
	 * @throws ClassCastException if the value cannot be interpreted as a boolean
	 */
	public Boolean getBoolean(String fieldName) {

		if (map.get(fieldName) == null) {
			return false;
		}

		String valStr = map.get(fieldName).toString();

		if ("1".equals(valStr) || "true".equalsIgnoreCase(valStr))
			return true;
		if ("0".equals(valStr) || "false".equalsIgnoreCase(valStr))
			return false;

		return (Boolean) map.get(fieldName);

	}

	/**
	 * Returns the boolean.
	 *
	 * @param fieldIndex field index for this operation
	 * @return the boolean
	 */
	public Boolean getBoolean(int fieldIndex) {
		return getBoolean(getFieldByIndex(fieldIndex));
	}

	/**
	 * Returns the boolean.
	 *
	 * @param fieldName field name for this operation
	 * @param defaultVal whether default value is enabled
	 * @return the boolean
	 */
	public Boolean getBoolean(String fieldName, boolean defaultVal) {
		return map.get(fieldName) == null ? defaultVal : getBoolean(fieldName);
	}

	/**
	 * Returns the integer.
	 *
	 * @param fieldName field name for this operation
	 * @return the integer
	 */
	public Integer getInteger(String fieldName) {
		return getInteger(fieldName, null);
	}

	/**
	 * Returns the integer.
	 *
	 * @param fieldIndex field index for this operation
	 * @return the integer
	 */
	public Integer getInteger(int fieldIndex) {
		return getInteger(getFieldByIndex(fieldIndex));
	}

	/**
	 * Converts numbers with {@link Number#intValue()} and parses string values as decimal integers.
	 * @param fieldName field to read
	 * @param defaultVal value for an absent or null field
	 * @return the integer result or the supplied default
	 * @throws NumberFormatException if a string is not a valid integer
	 * @throws ClassCastException if a present value is neither a string nor a number
	 */
	public Integer getInteger(String fieldName, Integer defaultVal) {
		if (map.get(fieldName) != null && map.get(fieldName) instanceof String) {
			return Integer.valueOf(map.get(fieldName).toString());
		}
		if (map.get(fieldName) == null) {
			return defaultVal;
		}

		return ((Number) map.get(fieldName)).intValue();
	}

	/**
	 * Returns the double.
	 *
	 * @param fieldName field name for this operation
	 * @return the double
	 */
	public Double getDouble(String fieldName) {
		return getDouble(fieldName, null);
	}

	/**
	 * Returns the double.
	 *
	 * @param fieldIndex field index for this operation
	 * @return the double
	 */
	public Double getDouble(int fieldIndex) {
		return getDouble(getFieldByIndex(fieldIndex));
	}

	/**
	 * Returns the double.
	 *
	 * @param fieldName field name for this operation
	 * @param defaultVal default value for this operation
	 * @return the double
	 */
	public Double getDouble(String fieldName, double defaultVal) {
		return getDouble(fieldName, Double.valueOf(defaultVal));
	}

	/**
	 * Returns the double.
	 *
	 * @param fieldName field name for this operation
	 * @param defaultVal default value for this operation
	 * @return the double
	 */
	public Double getDouble(String fieldName, Double defaultVal) {
		if (map.get(fieldName) != null && map.get(fieldName) instanceof String) {
			return Double.valueOf(map.get(fieldName).toString());
		}

		if (map.get(fieldName) == null) {
			return defaultVal;
		} else {
			return ((Number) map.get(fieldName)).doubleValue();
		}
	}

	/**
	 * Returns the float.
	 *
	 * @param fieldName field name for this operation
	 * @return the float
	 */
	public Float getFloat(String fieldName) {
		return getFloat(fieldName, null);
	}

	/**
	 * Returns the float.
	 *
	 * @param fieldIndex field index for this operation
	 * @return the float
	 */
	public Float getFloat(int fieldIndex) {
		return getFloat(getFieldByIndex(fieldIndex));
	}

	/**
	 * Returns the float.
	 *
	 * @param fieldName field name for this operation
	 * @param defaultVal default value for this operation
	 * @return the float
	 */
	public Float getFloat(String fieldName, float defaultVal) {
		return getFloat(fieldName, Float.valueOf(defaultVal));
	}

	/**
	 * Returns the float.
	 *
	 * @param fieldName field name for this operation
	 * @param defaultVal default value for this operation
	 * @return the float
	 */
	public Float getFloat(String fieldName, Float defaultVal) {
		if (map.get(fieldName) != null && map.get(fieldName) instanceof String) {
			return Float.valueOf(map.get(fieldName).toString());
		}

		if (map.get(fieldName) == null) {
			return defaultVal;
		}

		return ((Number) map.get(fieldName)).floatValue();

	}

	/**
	 * Returns the long.
	 *
	 * @param fieldName field name for this operation
	 * @return the long
	 */
	public Long getLong(String fieldName) {
		return getLong(fieldName, null);
	}

	/**
	 * Returns the long.
	 *
	 * @param fieldIndex field index for this operation
	 * @return the long
	 */
	public Long getLong(int fieldIndex) {
		return getLong(getFieldByIndex(fieldIndex));
	}

	/**
	 * Returns the long.
	 *
	 * @param fieldName field name for this operation
	 * @param defaultVal default value for this operation
	 * @return the long
	 */
	public Long getLong(String fieldName, long defaultVal) {
		return getLong(fieldName, Long.valueOf(defaultVal));
	}

	/**
	 * Returns the long.
	 *
	 * @param fieldName field name for this operation
	 * @param defaultVal default value for this operation
	 * @return the long
	 */
	public Long getLong(String fieldName, Long defaultVal) {
		if (map.get(fieldName) != null && map.get(fieldName) instanceof String) {
			return Long.valueOf(map.get(fieldName).toString());
		}
		if (map.get(fieldName) == null) {
			return defaultVal;
		}

		return ((Number) map.get(fieldName)).longValue();

	}

	/**
	 * Returns the number.
	 *
	 * @param fieldName field name for this operation
	 * @return the number
	 */
	public Number getNumber(String fieldName) {
		return getNumber(fieldName, null);
	}

	/**
	 * Returns the number.
	 *
	 * @param fieldIndex field index for this operation
	 * @return the number
	 */
	public Number getNumber(int fieldIndex) {
		return getNumber(getFieldByIndex(fieldIndex));
	}

	/**
	 * Returns the number.
	 *
	 * @param fieldName field name for this operation
	 * @param defaultVal default value for this operation
	 * @return the number
	 */
	public Number getNumber(String fieldName, Number defaultVal) {
		if (map.get(fieldName) != null && map.get(fieldName) instanceof String) {
			try {
				return NumberFormat.getInstance().parse((String) map.get(fieldName));
			} catch (ParseException e) {
				e.printStackTrace();
			}
		}
		if (map.get(fieldName) == null) {
			return defaultVal;
		}
		return ((Number) map.get(fieldName)).longValue();
	}

	/**
	 * Reads a field without converting its value.
	 * @param fieldName key to look up
	 * @return the stored reference or null
	 */
	public Object getValue(String fieldName) {
		return map.get(fieldName);
	}

	/**
	 * Returns the value.
	 *
	 * @param fieldIndex field index for this operation
	 * @return the value
	 */
	public Object getValue(int fieldIndex) {
		return getValue(getFieldByIndex(fieldIndex));
	}

	/**
	 * Returns the instant.
	 *
	 * @param fieldName field name for this operation
	 * @return the instant
	 */
	public Instant getInstant(String fieldName) {
		return getInstant(fieldName, null);
	}

	/**
	 * Returns the instant.
	 *
	 * @param fieldName field name for this operation
	 * @param defaultVal default value for this operation
	 * @return the instant
	 */
	public Instant getInstant(String fieldName, Instant defaultVal) {
		if (map.get(fieldName) != null) {
			if (map.get(fieldName) instanceof Instant) {
				return ((Instant) map.get(fieldName));
			}

			if (map.get(fieldName) instanceof String) {
				return Instant.parse(map.get(fieldName).toString());
			}
		}
		return defaultVal;
	}

	/**
	 * Returns the instant.
	 *
	 * @param fieldIndex field index for this operation
	 * @return the instant
	 */
	public Instant getInstant(int fieldIndex) {
		return getInstant(getFieldByIndex(fieldIndex));
	}

	/**
	 * Reads a nested object, wrapping an existing map by reference or parsing string text.
	 * @param fieldName field to read
	 * @return nested object, or null if absent or a value of an unsupported type
	 * @throws JsonEncodeException if conversion throws an exception
	 */
	@SuppressWarnings("unchecked")
	public JsonObject getJsonObject(String fieldName) {

		try {
			if (map.get(fieldName) == null) {
				return null;
			}
			if (map.get(fieldName) instanceof JsonObject) {
				return (JsonObject) map.get(fieldName);
			} else if (map.get(fieldName) instanceof LinkedHashMap) {
				return new JsonObject((Map<String, Object>) map.get(fieldName));
			} else if (map.get(fieldName) instanceof Map) {
				return new JsonObject((Map<String, Object>) map.get(fieldName));
			} else if (map.get(fieldName) instanceof ArrayList) {
				try {
					return getJsonObjectFromList(((ArrayList<LinkedHashMap<String, Object>>) map.get(fieldName)));
				} catch (Exception e) {
					new JsonEncodeException(e.getMessage());
				}
			} else if (map.get(fieldName) instanceof String) {
				return new JsonObject((String) map.get(fieldName));
			}
			return null;

		} catch (Exception e) {
			throw new JsonEncodeException(e.getMessage());
		}

	}

	/**
	 * Reads an array from an existing wrapper, a list, JSON text or an {@code int[]}.
	 * The wrapper for a list shares its storage with the source.
	 * @param fieldName field to read
	 * @param Default fallback for missing, null or unsupported non-array values
	 * @return the nested array or the supplied default
	 */
	@SuppressWarnings({ "rawtypes" })
	public JsonArray getJsonArray(String fieldName, JsonArray Default) {

		if (map.get(fieldName) == null) {
			return Default;
		}
		if (map.get(fieldName) instanceof JsonArray) {
			return (JsonArray) map.get(fieldName);
		} else if (map.get(fieldName) instanceof List) {
			return new JsonArray((List) map.get(fieldName));
		}
		if (map.get(fieldName) instanceof String) {
			return new JsonArray(map.get(fieldName).toString());
		}
		if (map.get(fieldName).getClass().isArray()) {
			JsonArray result = new JsonArray();
			for (int val : (int[]) map.get(fieldName)) {
				result.add(val);
			}

			return result;
		}
		return Default;

	}

	/**
	 * Returns the JSON array.
	 *
	 * @param fieldName field name for this operation
	 * @return the JSON array
	 */
	public JsonArray getJsonArray(String fieldName) {
		return getJsonArray(fieldName, null);
	}

	/**
	 * Returns the JSON object from list.
	 *
	 * @param list list for this operation
	 * @return the JSON object from list
	 */
	public static JsonObject getJsonObjectFromList(List<LinkedHashMap<String, Object>> list) {
		JsonObject result = new JsonObject();
		for (LinkedHashMap<String, Object> entry : list) {
			try {
				entry.entrySet().forEach(ce -> {
					result.put(ce.getKey(), ce.getValue());
				});

			} catch (Exception e) {
				return null;
			}
		}
		;
		return result;
	}

	/**
	 * Associates a field with a value in the backing map.
	 * @param key field name
	 * @param val value to store, possibly null
	 * @return this object
	 */
	public JsonObject put(String key, Object val) {
		map.put(key, val);
		return this;
	}

	/**
	 * Finds a key in the map's current iteration order.
	 * @param fieldName key to find
	 * @return zero-based position, or minus one if absent
	 */
	public int getIndexOfField(String fieldName) {
		int i = 0;
		for (String k : map.keySet()) {
			if (k.equals(fieldName)) {
				return i;
			}
			i++;
		}
		return -1;
	}

	/**
	 * Finds a field name in the map's current iteration order.
	 * @param fieldIndex zero-based position
	 * @return the key at that position, or null if out of range
	 */
	public String getFieldByIndex(int fieldIndex) {
		int i = 0;
		for (String k : map.keySet()) {
			if (fieldIndex == i) {
				return k;
			}
			i++;
		}
		return null;
	}

	@Override
	public String toString() {
		return encode();
	}

	/** {@return the to pretty string result} */
	public String toPrettyString() {
		try {
			return new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(map);
		} catch (JsonProcessingException e) {
			e.printStackTrace();
			return null;
		}
	}

	/** {@return the size} */
	public int size() {
		return map.size();
	}

	@Override
	public Iterator<Map.Entry<String, Object>> iterator() {
		return new EntryIterator(map.entrySet().iterator());
	}

	static Stream<JsonObject> streamJsonObject(Iterator<JsonObject> iterator) {
		Iterable<JsonObject> iterable = () -> iterator;
		return StreamSupport.stream(iterable.spliterator(), false);
	}

	static <T> Stream<T> stream(Iterator<T> iterator) {
		Iterable<T> iterable = () -> iterator;
		return StreamSupport.stream(iterable.spliterator(), false);
	}

	/** Iterates over object entries through the JSON value adapter. */
	private static class EntryIterator implements Iterator<Map.Entry<String, Object>> {
		final Iterator<Map.Entry<String, Object>> mapIterator;

		EntryIterator(Iterator<Map.Entry<String, Object>> mapIter) {
			this.mapIterator = mapIter;
		}

		@Override
		public boolean hasNext() {
			return mapIterator.hasNext();
		}

		@Override
		public Map.Entry<String, Object> next() {
			final Map.Entry<String, Object> entry = mapIterator.next();
			return entry;
		}

		@Override
		public void remove() {
			mapIterator.remove();
		}
	}

}
