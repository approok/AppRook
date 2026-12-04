package com.approok.cache.query.model;


import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Selects the starting object for {@link PathRef}. A path with no segments selects
 * that object itself.
 */
public enum RootTarget {
    /** Start traversal at the cache key. */
    @JsonProperty("KEY") KEY,
    /** Start traversal at the stored value. */
    @JsonProperty("VALUE") VALUE
}
