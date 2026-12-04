package com.approok.cache.snapshot;

/**
 * Identifies one load attempt on a selected target. Keep the entire ticket for
 * publication, replacement and cleanup. A target restart changes the incarnation.
 * @param scopeKey application-defined scope
 * @param targetNodeId selected target node
 * @param incarnation snapshot service lifetime identifier
 * @param revision server-issued identity for this attempt
 * @param generation caller-issued name for the attempted load
 */
public record SnapshotTicket(String scopeKey, String targetNodeId, String incarnation,
        String revision, String generation) { }
