package com.approok.core.json;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.approok.core.buffer.Buffer;

import java.io.Serializable;
import java.time.Instant;
import java.util.*;
import java.util.stream.Stream;

/**
 * Mutable wrapper for a list of JSON values. The typed accessors cast the stored value
 * and use zero-based indices. Use {@link #getNumber(int)} when parsing JSON with numbers
 * whose concrete Java types can vary.
 */
public class JsonArray implements Iterable<Object>, Serializable {

	private static final long serialVersionUID = 1L;
	/** List. */
	protected List<Object> mList;

	/** Creates an empty, resizable array. */
	public JsonArray() {
		this.mList = new ArrayList<>();
	}

	/**
	 * Parses JSON array text into a list.
	 * @param json JSON text such as {@code "[]"}
	 * @throws RuntimeException if parsing fails
	 */
	@SuppressWarnings("unchecked")
	public JsonArray(String json) {
		try {
			ObjectMapper mapper = new ObjectMapper();
			mapper.configure(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS, true);
			this.mList = mapper.readValue(json, List.class);
		} catch (Exception e) {
			throw new RuntimeException(e.getMessage());
		}
	}

	/**
	 * Shares an existing list as the array's backing storage.
	 * @param list backing list
	 */
	@SuppressWarnings("unchecked")
	public JsonArray(@SuppressWarnings("rawtypes") List list) {
		this.mList = list;
	}

	/**
	 * Parses a buffer's text into a list.
	 * @param buffer buffer exposing JSON array text
	 * @throws RuntimeException if parsing fails
	 */
	@SuppressWarnings("unchecked")
	public JsonArray(Buffer buffer) {
		try {
			ObjectMapper mapper = new ObjectMapper();
			mapper.configure(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS, true);
			this.mList = mapper.readValue(buffer.toString(), List.class);
		} catch (Exception e) {
			throw new RuntimeException(e.getMessage());
		}
	}

	/**
	 * Serializes this JSON array into an AppRook buffer.
	 *
	 * @return buffer containing the serialized data
	 */
	public Buffer toBuffer() {
		return Buffer.buffer(toString());
	}

	/**
	 * Interprets an element as a nested object. A stored linked map is wrapped by reference.
	 * @param index zero-based position
	 * @return nested object or null for a null element
	 * @throws IndexOutOfBoundsException if the index is outside the array
	 * @throws JsonEncodeException if the element cannot be converted
	 */
	@SuppressWarnings("unchecked")
	public JsonObject getJsonObject(int index) {

		if (mList.get(index) == null) {
			return null;
		}
		if (mList.get(index) instanceof JsonObject) {
			return (JsonObject) mList.get(index);
		} else if (mList.get(index) instanceof LinkedHashMap) {
			return new JsonObject((Map<String, Object>) mList.get(index));
		} else if (mList.get(index) instanceof ArrayList) {
			try {
				return JsonObject.getJsonObjectFromList(((ArrayList<LinkedHashMap<String, Object>>) mList.get(index)));
			} catch (Exception e) {
				new JsonEncodeException(e.getMessage());
			}
		}

		throw new JsonEncodeException();

	}

	/**
	 * Encodes the supplied value for this JSON array.
	 *
	 * @return the encode result
	 */
	public String encode() {
		try {
			if (mList == null || mList.size() == 0) {
				return "[]";
			}
			StringBuilder encodeBuilder = new StringBuilder();
			encodeBuilder.append("[");
			ObjectMapper mapper = new ObjectMapper();
			mapper.configure(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS, true);
			for (int i = 0; i < mList.size(); i++) {
				Object object = mList.get(i);

				encodeBuilder.append(JsonObject.encodeObject(mapper, object));

				if (i < mList.size() - 1) {
					encodeBuilder.append(",");
				}
			}
			encodeBuilder.append("]");
			return encodeBuilder.toString();
		} catch (Exception e) {
			throw new JsonDecodeException(e.getMessage());
		}

	}

	/**
	 * Removes all of the elements from this array (optional operation). The list
	 * will be empty after this call returns.
	 *
	 * @throws UnsupportedOperationException if the {@code clear} operation is not
	 *                                       supported by this list
	 */
	public void clear() {
		mList.clear();
	}

	/**
	 * Reads one stored element.
	 * @param <T> element type assumed by the caller
	 * @param index zero-based position
	 * @return the value at the position
	 * @throws IndexOutOfBoundsException if the position does not exist
	 */
	@SuppressWarnings("unchecked")
	public <T> T get(int index) {
		return (T) mList.get(index);
	}

	/**
	 * Reads one stored element.
	 * @param index zero-based position
	 * @return the value at the position
	 * @throws IndexOutOfBoundsException if the position does not exist
	 */
	public Object getValue(int index) {
		return mList.get(index);
	}

	/**
	 * Reads one stored element.
	 * @param index zero-based position
	 * @return the value at the position
	 * @throws IndexOutOfBoundsException if the position does not exist
	 */
	public String getString(int index) {
		return (String) mList.get(index);
	}

	/**
	 * Reads one stored element by casting and unboxing.
	 * @param index zero-based position
	 * @return the value at the position
	 * @throws IndexOutOfBoundsException if the position does not exist
	 * @throws NullPointerException if the element is null
	 */
	public boolean getBoolean(int index) {
		return (boolean) mList.get(index);
	}

	/**
	 * Reads one stored element by casting and unboxing.
	 * @param index zero-based position
	 * @return the value at the position
	 * @throws IndexOutOfBoundsException if the position does not exist
	 * @throws NullPointerException if the element is null
	 */
	public int getInt(int index) {
		return (int) mList.get(index);
	}

	/**
	 * Reads one stored element by casting and unboxing.
	 * @param index zero-based position
	 * @return the value at the position
	 * @throws IndexOutOfBoundsException if the position does not exist
	 * @throws NullPointerException if the element is null
	 */
	public long getLong(int index) {
		return (long) mList.get(index);
	}

	/**
	 * Reads one stored element by casting and unboxing.
	 * @param index zero-based position
	 * @return the value at the position
	 * @throws IndexOutOfBoundsException if the position does not exist
	 * @throws NullPointerException if the element is null
	 */
	public float getFloat(int index) {
		return (float) mList.get(index);
	}

	/**
	 * Reads one stored element by casting and unboxing.
	 * @param index zero-based position
	 * @return the value at the position
	 * @throws IndexOutOfBoundsException if the position does not exist
	 * @throws NullPointerException if the element is null
	 */
	public double getDouble(int index) {
		return (double) mList.get(index);
	}

	/**
	 * Reads one stored element.
	 * @param index zero-based position
	 * @return the value at the position
	 * @throws IndexOutOfBoundsException if the position does not exist
	 */
	public Number getNumber(int index) {
		return (Number) mList.get(index);
	}

	/**
	 * Reads one stored element.
	 * @param index zero-based position
	 * @return the value at the position
	 * @throws IndexOutOfBoundsException if the position does not exist
	 */
	public Instant getInstant(int index) {
		return (Instant) mList.get(index);
	}

	/** {@return the size} */
	public int size() {
		return mList.size();
	}

	/**
	 * Appends one element to the backing list.
	 * @param item value to append
	 * @return this array
	 */
	public JsonArray add(Object item) {
		mList.add(item);
		return this;
	}

	/**
	 * Appends the supplied values in order.
	 * @param items values to append
	 * @return this array
	 */
	public JsonArray addAll(List<Object> items) {
		mList.addAll(items);
		return this;
	}

	/**
	 * Replaces an element at an existing position.
	 * @param index zero-based position
	 * @param value replacement value
	 * @return this array
	 * @throws IndexOutOfBoundsException if the position does not exist
	 */
	public JsonArray set(int index, Object value) {
		if (index < 0 || index >= mList.size()) {
			throw new IndexOutOfBoundsException("Index: " + index + ", Size: " + mList.size());
		}
		mList.set(index, value);
		return this;
	}

	/**
	 * Creates a stream over the current array elements.
	 * @param <T> element type assumed by the caller
	 * @return a sequential stream
	 */
	@SuppressWarnings("unchecked")
	public <T> Stream<T> stream() {
		return (Stream<T>) JsonObject.stream(iterator());
	}

	/**
	 * Maps each element to an object when possible.
	 * @return a stream containing object wrappers and null for elements that cannot be mapped
	 */
	@SuppressWarnings("unchecked")
	public Stream<JsonObject> streamAsJsonObject() {
		return mList.stream().map(m -> {
			if (m instanceof JsonObject jom) {
				return jom;
			} else if (m instanceof Map) {
				return new JsonObject((Map<String, Object>) m);
			} else if (m instanceof ArrayList) {
				try {
					return JsonObject.getJsonObjectFromList(((ArrayList<LinkedHashMap<String, Object>>) m));
				} catch (Exception e) {
					new JsonEncodeException(e.getMessage());
				}
			}
			return null;

		});
	}

	/**
	 * Exposes the backing storage without conversion.
	 * @param <T> element type assumed by the caller
	 * @return the original list
	 */
	@SuppressWarnings("unchecked")
	public <T> List<T> asList() {
		return (List<T>) mList;
	}

	@Override
	public String toString() {
		return encode();
	}

	/** {@return the to pretty string result} */
	public String toPrettyString() {
		try {
			return new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(mList);
		} catch (JsonProcessingException e) {
			e.printStackTrace();
			return null;
		}
	}

	/** {@return the list} */
	@SuppressWarnings("rawtypes")
	@JsonIgnore
	public List getList() {
		return mList;
	}

	/**
	 * Exposes the existing list without inspecting its elements.
	 * @param <T> assumed element type
	 * @param type element class token, unused by this method
	 * @return the backing list
	 */
	@SuppressWarnings("unchecked")
	@JsonIgnore
	public <T> List<T> getList(Class<T> type) {
		return (List<T>) mList;
	}

	@Override
	public Iterator<Object> iterator() {
		return new ElementIterator(mList.iterator());
	}

	/** Iterates over array elements through the JSON value adapter. */
	private static class ElementIterator implements Iterator<Object> {

		final Iterator<Object> arrayIterator;

		ElementIterator(Iterator<Object> arrayIterator) {
			this.arrayIterator = arrayIterator;
		}

		@Override
		public boolean hasNext() {
			return arrayIterator.hasNext();
		}

		@Override
		public Object next() {
			return arrayIterator.next();
		}

		@Override
		public void remove() {
			arrayIterator.remove();
		}
	}
}
