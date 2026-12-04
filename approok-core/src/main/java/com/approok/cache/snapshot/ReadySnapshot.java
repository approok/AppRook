package com.approok.cache.snapshot;

/**
 * Identifies a view acknowledged after the target installs the complete immutable data.
 * Use it in count requests while its ticket is current.
 * @param ticket fence for the load attempt
 * @param publicationId identity assigned to the installed view
 */
public record ReadySnapshot(SnapshotTicket ticket, String publicationId) { }
