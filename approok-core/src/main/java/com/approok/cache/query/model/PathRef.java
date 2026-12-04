package com.approok.cache.query.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.approok.cache.util.SqlishPrinter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Points to a cache entry's key, value, or a field inside either one.
 * Use {@link #key()} to refer to the whole key, or pass a path such as
 * {@code items[0].price} to {@link #parseValue(String)} to reach the price
 * of the first item in the value.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public final class PathRef {

	@JsonProperty("root")
	private RootTarget root = RootTarget.VALUE;

	@JsonProperty("segments")
	private List<String> segments = List.of();

	/** Creates a path to the entire entry value. */
	public PathRef() {
	}

	/**
	 * Copies an ordered sequence of already parsed segments.
	 * @param root entry component from which to start
	 * @param segments steps, or null for the entire root
	 * @throws NullPointerException if the list contains a null segment
	 */
	public PathRef(RootTarget root, List<String> segments) {
		this.root = root;
		this.segments = segments == null ? List.of() : List.copyOf(segments);
	}
	
	/**
	 * Uses the supplied array as the backing storage for a nonempty path. Changes to its
	 * elements are visible through {@link #getSegments()}.
	 * @param root entry component from which to start
	 * @param segments parsed steps, or a null or empty array for the entire root
	 */
	public PathRef(RootTarget root, String... segments) {
	    this.root = root;
	    this.segments = (segments == null || segments.length == 0)
	            ? java.util.List.of()
	            : java.util.Arrays.asList(segments);
	}


	/** {@return the entry component selected before resolving any segments} */
	public RootTarget getRoot() {
		return root;
	}

	/** {@return the stored sequence in traversal order, empty for the root itself} */
	public List<String> getSegments() {
		return segments;
	}

	/** {@return a path to the whole cache key} */
	public static PathRef key() {
		return new PathRef(RootTarget.KEY, List.of());
	}

	/**
	 * Turns a dotted path into steps through a cache entry's value.
	 * For example, {@code items[].price} selects {@code items}, visits each
	 * element, then selects its {@code price}. The parser keeps bracket text
	 * as written. Use a zero-based index like {@code [0]} or {@code []}
	 * when the query needs to evaluate that step.
	 *
	 * @param dotted the path to follow, or {@code null} or blank for the whole value
	 * @return the parsed path starting at the entry's value
	 */
	public static PathRef parseValue(String dotted) {
		return new PathRef(RootTarget.VALUE, split(dotted));
	}

	private static List<String> split(String dotted) {
		if (dotted == null || dotted.isBlank())
			return List.of();
		List<String> out = new ArrayList<>();
		String[] parts = dotted.split("\\.");
		for (String p : parts) {
			if (p.isEmpty())
				continue;
			int idx = 0;
			StringBuilder buf = new StringBuilder();
			while (idx < p.length()) {
				char c = p.charAt(idx);
				if (c == '[') {
					if (buf.length() > 0) {
						out.add(buf.toString());
						buf.setLength(0);
					}
					int end = p.indexOf(']', idx);
					if (end < 0) { // malformed, keep remainder
						out.add(p.substring(idx));
						break;
					}
					out.add(p.substring(idx, end + 1)); // e.g. "[0]"
					idx = end + 1;
				} else {
					buf.append(c);
					idx++;
				}
			}
			if (buf.length() > 0)
				out.add(buf.toString());
		}
		return out.isEmpty() ? Collections.emptyList() : out;
	}

	/**
	 * Returns the SQL-like representation via SqlishPrinter.
	 */
	@Override
	public String toString() {
		return SqlishPrinter.formatPath(this);
	}
}
