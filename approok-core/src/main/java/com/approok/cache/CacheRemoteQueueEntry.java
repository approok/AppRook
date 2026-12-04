package com.approok.cache;

import com.approok.core.async.Promise;
import com.approok.core.message.AbstractInteractMessage;
import org.apache.commons.lang3.SerializationUtils;

/** Immutable operation snapshot; delivery diagnostics remain readable while blocked. */
public class CacheRemoteQueueEntry {
    private final byte[] message;
    private final String targetNodeId;
    String targetIdentity;
    final Promise<AbstractInteractMessage> completion = Promise.promise();
    volatile int attempts;
    volatile Throwable lastFailure;
    volatile boolean blocked;
    volatile boolean delivered;
    volatile boolean handedOff;
    String stream;
    long sequence;
    long index;
    long operationTerm;

    /**
     * Creates a cache remote queue entry with the supplied destination node identifier and message.
     *
     * @param targetNodeId destination node identifier
     * @param message message to process
     */
    public CacheRemoteQueueEntry(String targetNodeId, CacheMessage<?> message) {
        this(targetNodeId, SerializationUtils.serialize(message.copy()));
    }

    private CacheRemoteQueueEntry(String targetNodeId, byte[] serializedMessage) {
        this.targetNodeId = targetNodeId;
        this.message = serializedMessage;
    }

    /** Shares the frozen message when one shard write is queued for several destinations. */
    CacheRemoteQueueEntry forPartitionReplica(String identity) {
        var copy = new CacheRemoteQueueEntry(identity, message);
        copy.targetIdentity = identity;
        return copy;
    }

    CacheRemoteQueueEntry(CacheDurableStore.Pending pending, String stream) {
        targetNodeId = pending.nodeId(); targetIdentity = pending.identity(); message = pending.message();
        index = pending.sequence(); sequence = pending.operationSequence() > 0 ? pending.operationSequence() : index;
        this.stream = pending.stream() == null ? stream : pending.stream(); operationTerm = pending.operationTerm();
        attempts = pending.attempts(); blocked = pending.blocked();
    }
    CacheDurableStore.Pending pending() {
        return new CacheDurableStore.Pending(index == 0 ? sequence : index, targetNodeId, targetIdentity, message, attempts, blocked,
                stream, sequence, operationTerm);
    }

    /** {@return the destination node identifier} */
    public String getTargetNodeId() { return targetNodeId; }
    /** {@return the target identity} */
    public String getTargetIdentity() { return targetIdentity; }
    /** {@return the message} */
    public CacheMessage<?> getMessage() {
        CacheMessage<?> snapshot = CacheJournalInput.deserialize(message);
        if (stream != null) {
            snapshot.setReplicationStream(stream);
            snapshot.setReplicationSequence(sequence);
        }
        return snapshot;
    }
    /** {@return the attempts} */
    public int getAttempts() { return attempts; }
    /** {@return the last failure} */
    public Throwable getLastFailure() { return lastFailure; }
    /** {@return whether blocked is set} */
    public boolean isBlocked() { return blocked; }
    /** {@return whether delivered is set} */
    public boolean isDelivered() { return delivered; }
    /**
     * The new primary durably accepted responsibility; the target may still be offline.
     *
     * @return whether handed off is set
     */
    public boolean isHandedOff() { return handedOff; }
    /** {@return the size bytes} */
    public int getSizeBytes() { return message.length; }
}
