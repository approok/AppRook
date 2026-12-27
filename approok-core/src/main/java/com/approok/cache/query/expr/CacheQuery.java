package com.approok.cache.query.expr;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.approok.cache.query.model.Aggregation;
import com.approok.cache.query.model.AggregationOp;
import com.approok.cache.query.model.OrderBy;
import com.approok.cache.query.model.PathRef;
import com.approok.cache.util.SqlishPrinter;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Mutable description of a cache request. Build a filter with {@link Q}, set row options,
 * then pass it to {@link com.approok.cache.AppRookCache#query}. Each fluent setter modifies
 * and returns this instance. Use a separate descriptor for a scalar count and submit it
 * with {@link com.approok.cache.AppRookCache#aggregate}. Scalar counts reject ordering,
 * pagination, pruning and custom result types.
 */
public final class CacheQuery implements Serializable {

	private static final long serialVersionUID = 1L;

	/** Root WHERE expression tree. */
	@JsonProperty("where")
	private Expr where;

	/** ORDER BY definitions. */
	@JsonProperty("orderBy")
	private List<OrderBy> orderBy;

	/** LIMIT value (nullable). */
	@JsonProperty("limit")
	private Integer limit;

	/** OFFSET value (nullable). */
	@JsonProperty("offset")
	private Integer offset;

	/** Whether pruning (value subset extraction) is enabled. */
	@JsonProperty("pruneMatches")
	private Boolean pruneMatches;

	/** Optional list of VALUE-root fields to prune (e.g. ["orders"]). */
	@JsonProperty("pruneTargets")
	private List<String> pruneTargets;

	/** Optional flag for result type (future use). */
	@JsonProperty("resultType")
	private String resultType;

	/** Aggregation. */
	@JsonProperty("aggregation")
	private Aggregation aggregation;
	// ---------------------------------------------------------------------
	// Constructors
	// ---------------------------------------------------------------------

	/** Creates an unrestricted row query with an empty sort list. */
	public CacheQuery() {
		this.orderBy = new ArrayList<>();
	}

	// ---------------------------------------------------------------------
	// Fluent builders
	// ---------------------------------------------------------------------

	/**
	 * Replaces the row filter.
	 * @param expr predicate, or null to match all entries
	 * @return this query
	 */
	public CacheQuery where(Expr expr) {
		this.where = expr;
		return this;
	}

	/**
	 * Replaces the sort list with a view backed by the supplied array.
	 * @param orderBys sort clauses in decreasing priority
	 * @return this query
	 */
	public CacheQuery orderBy(OrderBy... orderBys) {
		this.orderBy = Arrays.asList(orderBys);
		return this;
	}

	/**
	 * Stores the supplied sort list by reference.
	 * @param orderBys clauses in decreasing priority, or null for traversal order
	 * @return this query
	 */
	public CacheQuery orderBy(List<OrderBy> orderBys) {
		this.orderBy = orderBys;
		return this;
	}

	/**
	 * Sets how many rows an ordinary row query can return. The local evaluator treats zero
	 * and negative values as an empty page.
	 * @param limit maximum rows, or null for no limit
	 * @return this query
	 */
	public CacheQuery limit(Integer limit) {
		this.limit = limit;
		return this;
	}

	/**
	 * Sets how many matching rows to skip before collecting an ordinary page. The local
	 * evaluator clamps negative offsets to zero.
	 * @param offset row count, or null to start with the first row
	 * @return this query
	 */
	public CacheQuery offset(Integer offset) {
		this.offset = offset;
		return this;
	}

	/**
	 * Requests array element selection in returned values. For wildcard predicates joined
	 * by OR, pruning applies the children sequentially even though entry matching uses OR.
	 * @param value true to enable pruning, null or false to disable
	 * @return this query
	 */
	public CacheQuery pruneMatches(Boolean value) {
		this.pruneMatches = value;
		return this;
	}

	/**
	 * Restricts which top-level value fields may have elements removed when pruning is enabled.
	 * @param targets field names, or null or empty for all eligible fields
	 * @return this query
	 */
	public CacheQuery pruneTargets(String... targets) {
		this.pruneTargets = (targets == null) ? null : Arrays.asList(targets);
		return this;
	}

	/**
	 * Stores the supplied field selection by reference.
	 * @param targets eligible top-level fields, or null or empty for all
	 * @return this query
	 */
	public CacheQuery pruneTargets(List<String> targets) {
		this.pruneTargets = targets;
		return this;
	}

	/**
	 * Stores a result-type hint. The local row evaluator does not interpret it.
	 * @param type application hint, or null to clear it
	 * @return this query
	 */
	public CacheQuery resultType(String type) {
		this.resultType = type;
		return this;
	}

	// ---------------------------------------------------------------------
	// Getters
	// ---------------------------------------------------------------------

	/** {@return the current filter, or null for all entries} */
	public Expr getWhere() {
		return where;
	}

	/** {@return the current sort list, possibly empty or null} */
	public List<OrderBy> getOrderBy() {
		return orderBy;
	}

	/** {@return the configured row cap, or null if unset} */
	public Integer getLimit() {
		return limit;
	}

	/** {@return the configured number of rows to skip, or null if unset} */
	public Integer getOffset() {
		return offset;
	}

	/** {@return the stored pruning flag, or null if unset} */
	public Boolean getPruneMatches() {
		return pruneMatches;
	}

	/** {@return the stored list of eligible top-level fields, possibly null} */
	public List<String> getPruneTargets() {
		return pruneTargets;
	}

	/** {@return the result-type hint, or null if unset} */
	public String getResultType() {
		return resultType;
	}

	/** {@return the aggregate descriptor, or null for ordinary rows} */
	public Aggregation getAggregation() {
		return aggregation;
	}

	/**
	 * Replaces the aggregate operation.
	 * @param aggregation selection or counting descriptor, or null for ordinary rows
	 * @return this query
	 */
	public CacheQuery aggregation(Aggregation aggregation) {
		this.aggregation = aggregation;
		return this;
	}

    /**
     * Counts matching entries, including entries missing any particular field.
     * @return this query for submission to the scalar aggregate API
     */
    public CacheQuery count() {
        return aggregation(new Aggregation(AggregationOp.COUNT, null));
    }

    /**
     * Counts matching entries with a non-null scalar field, including duplicates.
     * @param valuePath single dotted field in the entry value
     * @return this query for submission to the scalar aggregate API
     * @throws IllegalArgumentException if the path is blank, contains an empty dotted component,
     *         brackets or an asterisk, or is null
     */
    public CacheQuery count(String valuePath) {
        return aggregation(new Aggregation(AggregationOp.COUNT_FIELD, scalarPath(valuePath)));
    }

    /**
     * Counts different non-null scalar values. String comparisons are case-sensitive and
     * numeric distinct identity uses decimal normalization.
     * @param valuePath single dotted field in the entry value
     * @return this query for submission to the scalar aggregate API
     * @throws IllegalArgumentException if the path is blank, contains an empty dotted component,
     *         brackets or an asterisk, or is null
     */
    public CacheQuery countDistinct(String valuePath) {
        return aggregation(new Aggregation(AggregationOp.COUNT_DISTINCT, scalarPath(valuePath)));
    }

    private static PathRef scalarPath(String path) {
        if (path == null || path.isBlank() || path.startsWith(".") || path.endsWith(".")
                || path.contains("..") || path.contains("[") || path.contains("]") || path.contains("*"))
            throw new IllegalArgumentException("A single dotted VALUE path is required");
        return PathRef.parseValue(path);
    }

	/**
	 * Selects a matching entry with the smallest comparison value. A wildcard contributes
	 * the minimum of the values resolved within each entry.
	 * @param valuePath dotted value path, optionally containing an array wildcard
	 * @return this query
	 */
	public CacheQuery minBy(String valuePath) {
		this.aggregation = new Aggregation(
				AggregationOp.MIN_BY,
				PathRef.parseValue(valuePath));
		return this;
	}

	/**
	 * Selects a matching entry with the largest comparison value. A wildcard contributes
	 * the maximum of the values resolved within each entry.
	 * @param valuePath dotted value path, optionally containing an array wildcard
	 * @return this query
	 */
	public CacheQuery maxBy(String valuePath) {
		this.aggregation = new Aggregation(
				AggregationOp.MAX_BY,
				PathRef.parseValue(valuePath));
		return this;
	}

	// ---------------------------------------------------------------------
	// Static helpers
	// ---------------------------------------------------------------------

	/** {@return a new, unrestricted row query} */
	public static CacheQuery all() {
		return new CacheQuery();
	}

	/**
	 * Creates a query with pruning enabled. Without a filter or an extremum on a wildcard
	 * path there is no element selection to apply.
	 * @param targets eligible top-level value fields, null or empty for all
	 * @return a new unrestricted query with pruning enabled
	 */
	public static CacheQuery allPruned(String... targets) {
		return new CacheQuery().pruneMatches(true).pruneTargets(targets);
	}

	// ---------------------------------------------------------------------
	// Utility
	// ---------------------------------------------------------------------

	@Override
	public String toString() {
		StringBuilder sb = new StringBuilder();
		String w = (where == null) ? "(true)" : where.toString();
		sb.append("WHERE ").append(w);

		String ob = SqlishPrinter.formatOrderBy(orderBy);
		if (!ob.isBlank())
			sb.append(ob);
		if (limit != null)
			sb.append(" LIMIT ").append(limit);
		if (offset != null)
			sb.append(" OFFSET ").append(offset);

		if (Boolean.TRUE.equals(pruneMatches)) {
			if (pruneTargets != null && !pruneTargets.isEmpty()) {
				sb.append(" /*PRUNED:").append(String.join(",", pruneTargets)).append("*/");
			} else {
				sb.append(" /*PRUNED*/");
			}
		}

		if (aggregation != null && aggregation.getOp() != null && aggregation.getPath() != null) {
			sb.append(" /*")
					.append(aggregation.getOp())
					.append(" BY ")
					.append(aggregation.getPath())
					.append("*/");
		}
		return sb.toString();
	}
}
