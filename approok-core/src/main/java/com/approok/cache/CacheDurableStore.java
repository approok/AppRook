package com.approok.cache;

import org.apache.commons.lang3.SerializationUtils;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import java.util.zip.CRC32C;
import static java.nio.file.StandardOpenOption.*;

/**
 * Writes and recovers a per-cache transaction journal. Forced records combine a replica
 * mutation with its receipt or a primary mutation with its complete replication outbox.
 * Recovery discards an
 * incomplete tail frame and rejects a complete corrupt frame. Checkpoints replace the
 * journal atomically. Mutations made directly through the exposed backing map bypass
 * journal writes.
 */
final class CacheDurableStore implements AutoCloseable {
    private static final int MAGIC = 0x57494f31;
    private static final int HEADER = 16;
    /**
     * Durable representation of a queued replication message and its delivery progress.
     *
     * @param sequence sequence for this operation
     * @param nodeId node identifier
     * @param identity identity for this operation
     * @param message message to process
     * @param attempts attempts for this operation
     * @param blocked whether blocked is enabled
     * @param stream stream for this operation
     * @param operationSequence operation sequence for this operation
     * @param operationTerm operation term for this operation
     */
    record Pending(long sequence, String nodeId, String identity, byte[] message, int attempts, boolean blocked,
                   String stream, long operationSequence, long operationTerm) implements Serializable {}
    /**
     * Records an applied operation sequence and the response that can be replayed on a retry.
     *
     * @param sequence sequence for this operation
     * @param code code for this operation
     * @param removedKeys removed keys for this operation
     */
    record Receipt(long sequence, int code, byte[] removedKeys) implements Serializable {}
    /**
     * Describes a cache data change and its optional replication receipt.
     *
     * @param key cache entry key
     * @param value cache entry value
     * @param removed removed for this operation
     * @param clear whether clear is enabled
     * @param stream stream for this operation
     * @param receipt receipt for this operation
     */
    record Mutation(Object key, Object value, List<Object> removed, boolean clear, String stream, Receipt receipt) implements Serializable {}
    /**
     * Records delivery attempts and whether an outbox entry is blocked.
     *
     * @param sequence sequence for this operation
     * @param attempts attempts for this operation
     * @param blocked whether blocked is enabled
     */
    private record Status(long sequence, int attempts, boolean blocked) implements Serializable {}
    /**
     * A journal transaction carrying a checkpoint or changes to recovered cache state.
     *
     * @param added added for this operation
     * @param ack acknowledgement
     * @param mutation mutation for this operation
     * @param checkpoint checkpoint for this operation
     * @param statuses statuses for this operation
     * @param leadership leadership for this operation
     * @param retired retired for this operation
     */
    private record Event(List<Pending> added, Long ack, Mutation mutation, State checkpoint, List<Status> statuses,
                         CachePrimaryHandoff.State leadership, List<Long> retired) implements Serializable {}

    /** Used only in shard journals. The legacy cache event and checkpoint schemas stay intact. */
    private record PartitionEvent(Event event, PartitionPrimaryJournal.State primary) implements Serializable {}
    private enum PartitionMetadata { PRIMARY }
    /** Recovered cache data, outbox messages, receipts, and leadership state. */
    static final class State implements Serializable {
        private static final long serialVersionUID = 1L;
        final String stream = UUID.randomUUID().toString();
        long sequence;
        final NavigableMap<Long, Pending> pending = new TreeMap<>();
        final Map<String, Receipt> receipts = new HashMap<>();
        final Map<Object, Object> data = new HashMap<>();
        CachePrimaryHandoff.State leadership;
    }
    private final Path path;
    private final long maxBytes;
    private FileChannel channel;
    private State state = new State();
    private boolean failed;
    private boolean closed;
    private long nextCompactionAt = 4L * 1024 * 1024;

    /**
     * Opens or creates a journal and recovers its state before use.
     * @param path journal path
     * @param maxBytes maximum journal capacity in bytes
     * @throws IllegalStateException if opening or recovery fails
     */
    CacheDurableStore(Path path, long maxBytes) {
        this.path = path; this.maxBytes = maxBytes;
        try {
            channel = FileChannel.open(path, CREATE, READ, WRITE);
            recover();
            nextCompactionAt = Math.max(nextCompactionAt, channel.size() * 2);
            if (channel.size() == 0) append(new Event(null, null, null, state, null, null, null)); // persist the stream even when empty
        } catch (Exception error) {
            try { if (channel != null) channel.close(); } catch (IOException ignored) { }
            throw new IllegalStateException("Cannot recover cache journal " + path, error);
        }
    }
    synchronized State state() { return state; }

    /** Confirms recovered metadata is durable before it can be published again. */
    synchronized void confirmDurability() {
        if (closed || failed) throw new IllegalStateException("Cache journal is closed or failed: " + path);
        try { channel.force(true); }
        catch (IOException error) {
            failed = true;
            throw new IllegalStateException("Cannot confirm cache journal durability " + path, error);
        }
    }
    synchronized void enqueue(List<CacheRemoteQueueEntry> entries) {
        mutateAndEnqueue(null, entries);
    }
    /** Commits cache data and all pending deliveries in one forced journal frame. */
    synchronized void mutateAndEnqueue(Mutation mutation, List<CacheRemoteQueueEntry> entries) {
        append(new Event(entries.stream().map(CacheRemoteQueueEntry::pending).toList(), null, mutation, null, null, null, null));
    }
    synchronized PartitionPrimaryJournal.State partitionPrimary() {
        return (PartitionPrimaryJournal.State) state.data.get(PartitionMetadata.PRIMARY);
    }

    synchronized void commitPartition(Mutation mutation, List<Pending> entries,
                                      PartitionPrimaryJournal.State partitionPrimary) {
        var event = new Event(entries, null, mutation, null, null, null, null);
        append(new PartitionEvent(event, partitionPrimary));
    }

    synchronized void acknowledge(long sequence) { append(new Event(null, sequence, null, null, null, null, null)); }
    synchronized void update(List<CacheRemoteQueueEntry> entries) {
        append(new Event(null, null, null, null, entries.stream()
                .map(entry -> new Status(entry.index, entry.attempts, entry.blocked)).toList(), null, null));
    }
    synchronized void mutate(Mutation mutation) { append(new Event(null, null, mutation, null, null, null, null)); }

    /** Checks the two append paths for a new placement before creating its name-reserving WAL. */
    static void checkInitialMutationCapacity(Mutation mutation, long maxBytes) {
        State initial = new State();
        Event update = new Event(null, null, mutation, null, null, null, null);
        long initialSize = checkpointSize(initial);
        long updateSize = (long) HEADER + SerializationUtils.serialize(update).length;
        if (initialSize > maxBytes || updateSize > maxBytes)
            throw new IllegalStateException("Cache journal transaction exceeds disk capacity");
        if (initialSize + updateSize > maxBytes && checkpointSize(apply(initial, update)) > maxBytes)
            throw new IllegalStateException("Cache journal disk capacity exceeded");
    }

    /** Rejects a planned mutation that could not fit even after journal compaction. */
    synchronized void checkMutationFitsCheckpoint(Mutation mutation) {
        var update = new Event(null, null, mutation, null, null, null, null);
        if ((long) HEADER + SerializationUtils.serialize(update).length > maxBytes)
            throw new IllegalStateException("Cache journal transaction exceeds disk capacity");
        State copy = SerializationUtils.deserialize(SerializationUtils.serialize(state));
        if (checkpointSize(apply(copy, update)) > maxBytes)
            throw new IllegalStateException("Cache journal disk capacity exceeded");
    }

    private static long checkpointSize(State state) {
        return (long) HEADER + SerializationUtils.serialize(new Event(null, null, null, state, null, null, null)).length;
    }
    synchronized void leadership(CachePrimaryHandoff.State leadership) {
        append(new Event(null, null, null, null, null, leadership, null));
    }
    synchronized void importHandoff(List<CacheRemoteQueueEntry> entries, CachePrimaryHandoff.State leadership) {
        append(new Event(entries.stream().map(CacheRemoteQueueEntry::pending).toList(), null, null, null, null, leadership, null));
    }
    synchronized void retireHandoff(List<Long> indices, CachePrimaryHandoff.State leadership) {
        append(new Event(null, null, null, null, null, leadership, indices));
    }

    private static State apply(State state, Serializable record) {
        if (record instanceof PartitionEvent partition) {
            State projected = apply(state, partition.event());
            projected.data.put(PartitionMetadata.PRIMARY, partition.primary());
            return projected;
        }
        Event event = (Event) record;
        if (event.checkpoint != null) state = event.checkpoint;
        if (event.added != null) for (Pending entry : event.added) {
            state.pending.put(entry.sequence, entry); state.sequence = Math.max(state.sequence, entry.sequence);
        }
        if (event.ack != null) state.pending.remove(event.ack);
        if (event.retired != null) event.retired.forEach(state.pending::remove);
        if (event.leadership != null) state.leadership = event.leadership;
        if (event.statuses != null) for (Status status : event.statuses) {
            Pending entry = state.pending.get(status.sequence);
            if (entry != null) state.pending.put(entry.sequence, new Pending(entry.sequence, entry.nodeId,
                    entry.identity, entry.message, status.attempts, status.blocked, entry.stream, entry.operationSequence, entry.operationTerm));
        }
        Mutation mutation = event.mutation;
        if (mutation != null) {
            if (mutation.clear) state.data.clear();
            if (mutation.removed != null) mutation.removed.forEach(state.data::remove);
            if (mutation.value != null) state.data.put(mutation.key, mutation.value);
            if (mutation.receipt != null) state.receipts.put(mutation.stream, mutation.receipt);
        }
        return state;
    }
    private static int checksum(byte[] bytes) { CRC32C crc = new CRC32C(); crc.update(bytes); return (int) crc.getValue(); }
    private static ByteBuffer frame(byte[] payload) {
        return ByteBuffer.allocate(HEADER + payload.length).putInt(MAGIC).putInt(payload.length)
                .putInt(~payload.length).putInt(checksum(payload)).put(payload).flip();
    }
    private void write(FileChannel output, byte[] payload) throws IOException {
        ByteBuffer bytes = frame(payload);
        while (bytes.hasRemaining()) output.write(bytes);
        output.force(true);
    }
    private void append(Serializable event) {
        if (closed || failed) throw new IllegalStateException("Cache journal is closed or failed: " + path);
        byte[] payload = SerializationUtils.serialize(event);
        if ((long) payload.length + HEADER > maxBytes) throw new IllegalStateException("Cache journal transaction exceeds disk capacity");
        Serializable frozen = SerializationUtils.deserialize(payload);
        try {
            long appendedSize = channel.size() + HEADER + payload.length;
            if (channel.size() >= nextCompactionAt || appendedSize > maxBytes) {
                State projected = apply(SerializationUtils.deserialize(SerializationUtils.serialize(state)), frozen);
                byte[] snapshot = SerializationUtils.serialize(new Event(null, null, null, projected, null, null, null));
                if (snapshot.length + HEADER <= maxBytes) {
                    replace(snapshot); state = projected;
                    nextCompactionAt = Math.max(4L * 1024 * 1024, 2L * (snapshot.length + HEADER));
                    return;
                }
                nextCompactionAt = Math.max(nextCompactionAt, channel.size() * 2);
            }
            if (appendedSize > maxBytes)
                throw new IllegalStateException("Cache journal disk capacity exceeded");
            channel.position(channel.size());
            write(channel, payload);
            // Keep the checkpoint image independent of mutable values supplied by the application.
            state = apply(state, frozen);
        } catch (IOException error) {
            failed = true; // a partial write has an uncertain outcome; never append behind it
            throw new IllegalStateException("Cannot durably commit cache transaction " + path, error);
        }
    }
    private void replace(byte[] snapshot) throws IOException {
        Path next = path.resolveSibling(path.getFileName() + ".next");
        try (FileChannel output = FileChannel.open(next, CREATE, TRUNCATE_EXISTING, WRITE)) { write(output, snapshot); }
        channel.close();
        try { Files.move(next, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
        finally { channel = FileChannel.open(path, READ, WRITE); }
    }
    private void recover() throws IOException {
        long position = 0, size = channel.size();
        if (size > maxBytes) throw new IOException("Existing journal exceeds configured disk capacity");
        while (position < size) {
            if (size - position < HEADER) break;
            ByteBuffer header = ByteBuffer.allocate(HEADER);
            readFully(header, position); header.flip();
            int magic = header.getInt(), length = header.getInt(), inverse = header.getInt(), crc = header.getInt();
            if (magic != MAGIC || length <= 0 || inverse != ~length || length > maxBytes - HEADER)
                throw new IOException("Corrupt cache journal header at " + position);
            if (size - position - HEADER < length) break;
            ByteBuffer body = ByteBuffer.allocate(length); readFully(body, position + HEADER);
            if (checksum(body.array()) != crc) throw new IOException("Corrupt cache journal transaction at " + position);
            state = apply(state, CacheJournalInput.deserialize(body.array()));
            position += HEADER + length;
        }
        if (position < size) { channel.truncate(position); channel.force(true); }
        channel.position(position);
    }
    private void readFully(ByteBuffer bytes, long position) throws IOException {
        while (bytes.hasRemaining()) {
            int count = channel.read(bytes, position);
            if (count < 0) throw new EOFException();
            position += count;
        }
    }
    synchronized void discard() {
        append(new Event(null, null, null, new State(), null, null, null));
    }
    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        try { channel.close(); } catch (IOException error) { throw new IllegalStateException(error); }
    }
}
