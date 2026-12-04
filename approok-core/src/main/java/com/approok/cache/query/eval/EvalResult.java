package com.approok.cache.query.eval;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.io.Serializable;
import java.util.List;

/**
 * A page of rows and execution metadata from one row query. An unordered limited scan
 * can terminate early, so {@link #getMatched()} describes the observed matches. The
 * entries are exposed by reference. Keep the result stable while sharing it.
 * @param <V> result value type
 */
public final class EvalResult<V> implements Serializable {

	private static final long serialVersionUID = 1L;

	/** Returned entries after WHERE / ORDER BY / LIMIT-OFFSET / pruning. */
	@JsonProperty("entries")
	private List<ResultEntry<V>> entries;

	/** Number of entries currently in the store (map.size()). */
	@JsonProperty("totalInStore")
	private long totalInStore;

	/** Number of entries iterated (scanned) during evaluation. */
	@JsonProperty("scanned")
	private long scanned;

	/**
	 * Number of entries that matched the WHERE clause before slicing (pre
	 * LIMIT/OFFSET).
	 */
	@JsonProperty("matched")
	private long matched;

	/** Number of entries actually returned (entries.size()). */
	@JsonProperty("returned")
	private int returned;

	/** Whether ORDER BY was applied. */
	@JsonProperty("ordered")
	private boolean ordered;

	/** Whether pruning was applied. */
	@JsonProperty("pruned")
	private boolean pruned;

	/** LIMIT value from the query (may be null). */
	@JsonProperty("limit")
	private Integer limit;

	/** OFFSET value from the query (may be null). */
	@JsonProperty("offset")
	private Integer offset;

	/** Start wall-clock time in epoch millis. */
	@JsonProperty("startedAtMillis")
	private long startedAtMillis;

	/** Execution duration in nanoseconds. */
	@JsonProperty("durationNanos")
	private long durationNanos;

	/**
	 * Default constructor required by Jackson.
	 */
	public EvalResult() {
	}

	/**
	 * Builds the result and initializes returned count from the list size.
	 * @param entries selected rows, possibly null
	 * @param totalInStore observed store size
	 * @param scanned entries visited
	 * @param matched visited entries that satisfied the filter
	 * @param ordered whether sort ordering was applied
	 * @param pruned whether pruning was requested
	 * @param limit requested limit, possibly null
	 * @param offset requested offset, possibly null
	 * @param startedAtMillis wall-clock start in Unix epoch milliseconds
	 * @param durationNanos elapsed evaluation time in nanoseconds
	 */
	public EvalResult(
			List<ResultEntry<V>> entries,
			long totalInStore,
			long scanned,
			long matched,
			boolean ordered,
			boolean pruned,
			Integer limit,
			Integer offset,
			long startedAtMillis,
			long durationNanos) {
		this.entries = entries;
		this.totalInStore = totalInStore;
		this.scanned = scanned;
		this.matched = matched;
		this.returned = entries == null ? 0 : entries.size();
		this.ordered = ordered;
		this.pruned = pruned;
		this.limit = limit;
		this.offset = offset;
		this.startedAtMillis = startedAtMillis;
		this.durationNanos = durationNanos;
	}

	/**
	 * Entries returned from the query.
	 *
	 * @return the entries
	 */
	public List<ResultEntry<V>> getEntries() {
		return entries;
	}

	/**
	 * Stores the list by reference and recomputes returned count.
	 * @param entries selected rows, or null for a returned count of zero
	 */
	public void setEntries(List<ResultEntry<V>> entries) {
		this.entries = entries;
		this.returned = (entries == null ? 0 : entries.size());
	}

	/**
	 * Total entry count in underlying cache.
	 *
	 * @return the total in store
	 */
	public long getTotalInStore() {
		return totalInStore;
	}

	/**
	 * Sets the total in store.
	 *
	 * @param totalInStore new total in store
	 */
	public void setTotalInStore(long totalInStore) {
		this.totalInStore = totalInStore;
	}

	/**
	 * Number of entries scanned during evaluation.
	 *
	 * @return the scanned
	 */
	public long getScanned() {
		return scanned;
	}

	/**
	 * Sets the scanned.
	 *
	 * @param scanned new scanned
	 */
	public void setScanned(long scanned) {
		this.scanned = scanned;
	}

	/** {@return the number of matching entries encountered during this scan} */
	public long getMatched() {
		return matched;
	}

	/**
	 * Sets the matched.
	 *
	 * @param matched new matched
	 */
	public void setMatched(long matched) {
		this.matched = matched;
	}

	/**
	 * Number of entries returned in final list.
	 *
	 * @return the returned
	 */
	public int getReturned() {
		return returned;
	}

	/**
	 * Sets the returned.
	 *
	 * @param returned new returned
	 */
	public void setReturned(int returned) {
		this.returned = returned;
	}

	/**
	 * Whether ORDER BY was applied.
	 *
	 * @return whether ordered is set
	 */
	public boolean isOrdered() {
		return ordered;
	}

	/**
	 * Sets the ordered.
	 *
	 * @param ordered new ordered
	 */
	public void setOrdered(boolean ordered) {
		this.ordered = ordered;
	}

	/**
	 * Whether pruning was applied.
	 *
	 * @return whether pruned is set
	 */
	public boolean isPruned() {
		return pruned;
	}

	/**
	 * Sets the pruned.
	 *
	 * @param pruned new pruned
	 */
	public void setPruned(boolean pruned) {
		this.pruned = pruned;
	}

	/**
	 * LIMIT value.
	 *
	 * @return the limit
	 */
	public Integer getLimit() {
		return limit;
	}

	/**
	 * Sets the limit.
	 *
	 * @param limit new limit
	 */
	public void setLimit(Integer limit) {
		this.limit = limit;
	}

	/**
	 * OFFSET value.
	 *
	 * @return the offset
	 */
	public Integer getOffset() {
		return offset;
	}

	/**
	 * Sets the offset.
	 *
	 * @param offset new offset
	 */
	public void setOffset(Integer offset) {
		this.offset = offset;
	}

	/** {@return the wall-clock query start in Unix epoch milliseconds} */
	public long getStartedAtMillis() {
		return startedAtMillis;
	}

	/**
	 * Sets the started at in milliseconds.
	 *
	 * @param startedAtMillis new started at in milliseconds
	 */
	public void setStartedAtMillis(long startedAtMillis) {
		this.startedAtMillis = startedAtMillis;
	}

	/** {@return the elapsed evaluation time in nanoseconds} */
	public long getDurationNanos() {
		return durationNanos;
	}

	/**
	 * Sets the duration in nanoseconds.
	 *
	 * @param durationNanos new duration in nanoseconds
	 */
	public void setDurationNanos(long durationNanos) {
		this.durationNanos = durationNanos;
	}



	@Override
	public String toString() {
		return "EvalResult{" +
				"returned=" + returned +
				", matched=" + matched +
				", scanned=" + scanned +
				", totalInStore=" + totalInStore +
				", ordered=" + ordered +
				", pruned=" + pruned +
				", limit=" + limit +
				", offset=" + offset +
				", startedAtMillis=" + startedAtMillis +
				", durationNanos=" + durationNanos +
				'}';
	}
}
