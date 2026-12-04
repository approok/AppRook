package com.approok.cache.snapshot;

import java.util.Map;

/**
 * A row of the complete dataset supplied for snapshot publication. Values can be JSON
 * scalars, string-keyed maps and lists. Publication copies the supplied rows before
 * returning control to the caller.
 * @param key unique key within this publication
 * @param value JSON object fields for the row
 */
public record SnapshotRow(String key, Map<String, Object> value) { }
