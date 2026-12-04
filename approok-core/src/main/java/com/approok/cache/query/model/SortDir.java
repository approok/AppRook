package com.approok.cache.query.model;

/**
 * Determines whether smaller or larger values come first in an {@link OrderBy} clause.
 * Use {@link #ASC} for low to high and {@link #DESC} for high to low.
 */
public enum SortDir {
    /** Sorts in ascending order. */
    ASC, /** Sorts in descending order. */ DESC
}
