package com.approok.provider.core.logsearch;

import java.util.List;
import com.approok.core.json.JsonObject;

/**
 * Ordered records and a continuation cursor, or null when there is no further page.
 *
 * @param hits the matching log records in this page
 * @param next the continuation cursor, or {@code null} on the last page
 */
public record LogSearchPage(List<Hit> hits, LogSearchQuery.Cursor next) {
    /**
     * Copies the hits and stores the cursor needed to request the next page.
     *
     * @param hits the matching log records in this page
     * @param next the continuation cursor, or {@code null} on the last page
     */
    public LogSearchPage {
        hits = List.copyOf(hits);
    }

    /**
     * The indexing ID and the original AppRook JSON record.
     *
     * @param id the identifier of the resource
     * @param log the log record to store or return
     */
    public record Hit(String id, JsonObject log) { }
}
