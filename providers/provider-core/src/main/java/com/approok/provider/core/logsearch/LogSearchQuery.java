package com.approok.provider.core.logsearch;

import java.util.Objects;
import java.util.Set;
import com.approok.core.type.LogLevel;

/**
 * Filters one page of logs. A source filter matches the producer name or host exactly.
 * A missing filter or an empty level set leaves that criterion open. The time range
 * includes its lower bound and excludes its upper bound. Pass the previous page's
 * cursor to continue from its last returned log.
 *
 * @param text the search text, when supplied
 * @param levels the log levels to include, or an empty set to include all levels
 * @param trackingId the tracking identifier used to filter the log search
 * @param source an exact producer name or host to match, or {@code null} to omit this filter
 * @param fromMillis the inclusive lower time bound in epoch milliseconds
 * @param toMillis the exclusive upper time bound in epoch milliseconds
 * @param size the maximum number of search results in a page, from 1 to 100
 * @param after the last log's timestamp and ID from the previous page, or {@code null} for the first page
 */
public record LogSearchQuery(String text, Set<LogLevel> levels, String trackingId, String source,
                             Long fromMillis, Long toMillis, int size, Cursor after) {
    /**
     * Validates the page size and time bounds and copies the log level filter.
     *
     * @param text the search text, when supplied
     * @param levels the log levels to include, or an empty set to include all levels
     * @param trackingId the tracking identifier used to filter the log search
     * @param source an exact producer name or host to match, or {@code null} to omit this filter
     * @param fromMillis the inclusive lower time bound in epoch milliseconds
     * @param toMillis the exclusive upper time bound in epoch milliseconds
     * @param size the maximum number of search results in a page, from 1 to 100
     * @param after the last log's timestamp and ID from the previous page, or {@code null} for the first page
     * @throws IllegalArgumentException if the page size is outside 1 to 100 or both time bounds
     *     are present and the lower bound is greater than or equal to the upper bound
     */
    public LogSearchQuery {
        levels = levels == null ? Set.of() : Set.copyOf(levels);
        if (size < 1 || size > 100) throw new IllegalArgumentException("Log page size must be between 1 and 100");
        if (fromMillis != null && toMillis != null && fromMillis >= toMillis) {
            throw new IllegalArgumentException("The lower timestamp must precede the upper timestamp");
        }
    }

    /**
     * Starts a new page with the same filters and page size.
     *
     * @param cursor the previous page's continuation cursor, or {@code null} to start from the first page
     * @return a query that continues after the supplied cursor
     */
    public LogSearchQuery after(Cursor cursor) {
        return new LogSearchQuery(text, levels, trackingId, source, fromMillis, toMillis, size, cursor);
    }

    /**
     * Marks the last returned log by timestamp and ID. Results sort by descending timestamp,
     * then by ascending ID for logs with the same timestamp.
     *
     * @param timeStamp the last returned log's timestamp in epoch milliseconds
     * @param id the stable ID of that log
     */
    public record Cursor(long timeStamp, String id) {
        /**
         * Creates a continuation position.
         *
         * @param timeStamp the last returned log's timestamp in epoch milliseconds
         * @param id the non-null stable ID of that log
         */
        public Cursor {
            Objects.requireNonNull(id, "Cursor log ID is required");
        }
    }
}
