package com.approok.core.doc;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import com.approok.core.json.JsonObject;

/**
 * An array-backed document for field lookup by name or iteration by position. Use
 * {@link CompactDocumentFactory} to construct it from JSON or a map. The constructor
 * retains the arrays and reads their first {@link #size()} entries. Keep shared arrays
 * and values read-only. Field lookup scans from the start and returns the first match.
 * @author muharrem_ugurelli
 * @since 9.0.27-RC
 */
public final class CompactDocument implements WiDocument {

	private static final long serialVersionUID = 1L;

	/** Array of field names, aligned by index with {@link #values}. */
	private final String[] names;

	/** Array of field values, aligned by index with {@link #names}. */
	private final Object[] values;

	/** Number of valid entries in the document. */
	private final int size;

	/**
	 * Creates a new {@code CompactDocument} instance backed by the given arrays.
	 *
	 * @param names  array of field names (must not be {@code null})
	 * @param values array of field values (must not be {@code null})
	 * @param size   number of valid entries to consider within the arrays
	 * @throws IllegalArgumentException if {@code names} or {@code values} is
	 *                                  {@code null}, or if {@code size} is negative
	 *                                  or exceeds either array length
	 */
	public CompactDocument(String[] names, Object[] values, int size) {
		if (names == null || values == null)
			throw new IllegalArgumentException("names/values must not be null");
		if (size < 0 || size > names.length || size > values.length)
			throw new IllegalArgumentException("Invalid size: " + size);
		this.names = names;
		this.values = values;
		this.size = size;
	}

	/** Creates an empty document. */
	public CompactDocument() {
		this.names = null;
		this.values = null;
		this.size = 0;
	}

	/**
	 * Creates a new top-level JSON object and recursively converts values that are directly
	 * stored as compact documents. Other field values are passed through to the JSON object.
	 * @return the JSON object
	 */
	@Override
	public JsonObject toJsonObject() {
	    JsonObject obj = new JsonObject();
	    for (int i = 0; i < size; i++) {
	        Object v = values[i];
	        if (v instanceof CompactDocument cd) {
	            obj.put(names[i], cd.toJsonObject());
	        } else {
	            obj.put(names[i], v);
	        }
	    }
	    return obj;
	}

	/**
	 * Scans the logical field range in array order.
	 * @param key field name, possibly null
	 * @return the first matching value, or null if absent or stored as null
	 */
	@Override
	public Object get(String key) {
		if (key == null)
			return null;
		for (int i = 0; i < size; i++) {
			if (key.equals(names[i]))
				return values[i];
		}
		return null;
	}

	/**
	 * Returns a {@link Set} containing all field names in this document.
	 * <p>
	 * The returned set is a defensive copy and modifications will not affect the
	 * internal arrays.
	 *
	 * @return a set of field names
	 */
	@Override
	public Set<String> fieldNames() {
		Set<String> set = new HashSet<>(size);
		for (int i = 0; i < size; i++)
			set.add(names[i]);
		return set;
	}

	/**
	 * Returns the number of field entries in this document.
	 *
	 * @return the field count
	 */
	public int size() {
		return size;
	}

	/**
	 * Reads a field name directly from the backing array.
	 * @param i index in the logical range from zero to {@code size() - 1}
	 * @return the field name at that index
	 */
	public String nameAt(int i) {
		return names[i];
	}

	/**
	 * Reads a field value directly from the backing array.
	 * @param i index in the logical range from zero to {@code size() - 1}
	 * @return the value at that index, possibly null
	 */
	public Object valueAt(int i) {
		return values[i];
	}

	/**
	 * Returns a human-readable string representation of this document, formatted as
	 * {@code CompactDocument{key=value, ...}}.
	 *
	 * @return a concise textual representation of this document
	 */
	@Override
	public String toString() {
		StringBuilder sb = new StringBuilder("CompactDocument{");
		for (int i = 0; i < size; i++) {
			if (i > 0)
				sb.append(", ");
			sb.append(names[i]).append('=').append(values[i]);
		}
		sb.append('}');
		return sb.toString();
	}
}
