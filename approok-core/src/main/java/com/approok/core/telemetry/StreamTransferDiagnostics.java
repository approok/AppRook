package com.approok.core.telemetry;

import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;

/** Bounded sender observations from the current JVM. No path, address, or payload is retained. */
public final class StreamTransferDiagnostics {
    private static final int RECENT_LIMIT = 16;
    private static final int TRANSFER_LIMIT = 48;
    private static final int PART_LIMIT = 24;
    private static final long BUCKET_MS = 500;
    private static final int BUCKET_LIMIT = 1200;
    private static final long STARTED_AT = System.currentTimeMillis();
    private static final ArrayDeque<Event> recent = new ArrayDeque<>(RECENT_LIMIT);
    private static final LinkedHashMap<Long, Transfer> transfers = new LinkedHashMap<>();
    private static final TreeMap<Long, Bucket> buckets = new TreeMap<>();
    private static long transferSequence;
    private static long started;
    private static long acknowledged;
    private static long failed;
    private static long finalAcknowledgements;
    private static long filesStarted;
    private static long filesCompleted;
    private static long filesInterrupted;
    private static long sourceBytes;
    private static long evictedTransfers;

    private StreamTransferDiagnostics() {}

    /** A terminal outcome, or a part still awaiting a matching peer reply. */
    public enum Outcome { ACKNOWLEDGED, FINAL_ACK, FAILED, AWAITING_ACK }

    /** Lifecycle of a sender-to-target transfer attempt. */
    public enum State { ACTIVE, COMPLETED, INTERRUPTED }

    /** Local link outcome retained for the original Management view. */
    public record Event(long sequence, Outcome outcome, Long position, long observedAt) {}

    /** Source range and observed phase timestamps of an admitted part. */
    public record Part(long sequence, Long startPosition, Long endPosition, long startedAt,
            Long writtenAt, Long resolvedAt, Outcome outcome) {}

    /** Bound to a sender output target. The identifier is valid only in this JVM. */
    public record TransferReport(long id, boolean file, Long sourceSize, long startedAt, Long finishedAt,
            State state, Long lastAcknowledgedPosition, int pendingParts, boolean partsLimited, List<Part> parts) {}

    /** Counts of events in one aligned time bucket. */
    public record TimelineBucket(long fromMs, long filesStarted, long filesCompleted, long filesInterrupted,
            long sourceBytes, long acknowledgedBytes, long unknownByteAcks, long acknowledgedParts,
            long socketWriteBytes, long writtenParts) {}

    /** A consistent bounded observation of local sender activity. */
    public record Snapshot(long observedAt, long startedLinks, long pendingLinks, long acknowledgedLinks,
            long failedLinks, long finalAcknowledgements, List<Event> recent,
            long filesStarted, long filesCompleted, long filesInterrupted, long sourceBytes,
            long historyFromMs, long bucketMs, long evictedTransfers,
            List<TransferReport> transfers, List<TimelineBucket> timeline) {}

    private static final class Bucket {
        long started;
        long completed;
        long interrupted;
        long sourceBytes;
        long acknowledgedBytes;
        long unknownByteAcks;
        long acknowledgedParts;
        long socketWriteBytes;
        long writtenParts;

        TimelineBucket report(long from) {
            return new TimelineBucket(from, started, completed, interrupted, sourceBytes,
                    acknowledgedBytes, unknownByteAcks, acknowledgedParts, socketWriteBytes, writtenParts);
        }
    }

    /** A telemetry handle for one output target. */
    public static final class Transfer {
        private final long id;
        private final boolean file;
        private final Long sourceSize;
        private final long startedAt;
        private final ArrayDeque<Attempt> parts = new ArrayDeque<>(PART_LIMIT);
        private State state = State.ACTIVE;
        private Long finishedAt;
        private Long lastAcknowledgedPosition;
        private int pendingParts;
        private boolean partsLimited;

        private Transfer(long id, boolean file, Long sourceSize, long startedAt) {
            this.id = id;
            this.file = file;
            this.sourceSize = sourceSize;
            this.startedAt = startedAt;
        }

        /** Registers an admitted part. Missing offsets remain unknown. */
        public Attempt startPart(Long from, Long to) {
            synchronized (StreamTransferDiagnostics.class) {
                var attempt = new Attempt(this, ++started, from, to, System.currentTimeMillis());
                if (parts.size() == PART_LIMIT) {
                    parts.removeFirst();
                    partsLimited = true;
                }
                parts.addLast(attempt);
                pendingParts++;
                return attempt;
            }
        }

        /** Marks an observed end without a final ACK, including closure between parts. */
        public void interrupt() {
            synchronized (StreamTransferDiagnostics.class) {
                finish(State.INTERRUPTED, System.currentTimeMillis());
            }
        }

        private void finish(State next, long time) {
            if (state != State.ACTIVE) return;
            state = next;
            finishedAt = time;
            if (!file) return;
            var bucket = bucket(time);
            if (next == State.COMPLETED) {
                filesCompleted++;
                bucket.completed++;
            } else {
                filesInterrupted++;
                bucket.interrupted++;
            }
        }

        private TransferReport report() {
            return new TransferReport(id, file, sourceSize, startedAt, finishedAt, state, lastAcknowledgedPosition,
                    pendingParts, partsLimited, parts.stream().map(Attempt::report).toList());
        }
    }

    /** Records the socket write and the peer outcome independently. */
    public static final class Attempt {
        private final Transfer transfer;
        private final long sequence;
        private final Long from;
        private final Long to;
        private final long startedAt;
        private Long writtenAt;
        private Long resolvedAt;
        private Outcome outcome = Outcome.AWAITING_ACK;

        private Attempt(Transfer transfer, long sequence, Long from, Long to, long startedAt) {
            this.transfer = transfer;
            this.sequence = sequence;
            this.from = from;
            this.to = to;
            this.startedAt = startedAt;
        }

        /** Records acceptance of the serialized frame by the local socket write. */
        public void written(int frameBytes) {
            synchronized (StreamTransferDiagnostics.class) {
                if (writtenAt != null) return;
                writtenAt = System.currentTimeMillis();
                var bucket = bucket(writtenAt);
                bucket.writtenParts++;
                bucket.socketWriteBytes += frameBytes;
            }
        }

        /** Records the first terminal outcome; callbacks after it do not count again. */
        public void finish(Outcome next) {
            Objects.requireNonNull(next);
            if (next == Outcome.AWAITING_ACK) throw new IllegalArgumentException("Terminal outcome required");
            synchronized (StreamTransferDiagnostics.class) {
                if (resolvedAt != null) return;
                resolvedAt = System.currentTimeMillis();
                outcome = next;
                transfer.pendingParts--;
                if (next == Outcome.FAILED) {
                    failed++;
                    transfer.finish(State.INTERRUPTED, resolvedAt);
                } else {
                    acknowledged++;
                    transfer.lastAcknowledgedPosition = to;
                    var bucket = bucket(resolvedAt);
                    bucket.acknowledgedParts++;
                    if (from != null && to != null && from >= 0 && to >= from) bucket.acknowledgedBytes += to - from;
                    else bucket.unknownByteAcks++;
                    if (next == Outcome.FINAL_ACK) {
                        finalAcknowledgements++;
                        transfer.finish(State.COMPLETED, resolvedAt);
                    }
                }
                if (recent.size() == RECENT_LIMIT) recent.removeLast();
                recent.addFirst(new Event(sequence, next, to, resolvedAt));
            }
        }

        private Part report() {
            return new Part(sequence, from, to, startedAt, writtenAt, resolvedAt, outcome);
        }
    }

    /** Starts a local transfer without collecting any file or remote target identity. */
    public static synchronized Transfer begin(boolean file, Long sourceSize) {
        long now = System.currentTimeMillis();
        var transfer = new Transfer(++transferSequence, file, sourceSize, now);
        if (transfers.size() == TRANSFER_LIMIT) {
            // Prefer retaining active transfers when the detail list fills.
            var removal = transfers.values().stream().filter(item -> item.state != State.ACTIVE).findFirst()
                    .orElseGet(() -> transfers.firstEntry().getValue());
            transfers.remove(removal.id);
            evictedTransfers++;
        }
        transfers.put(transfer.id, transfer);
        if (file) {
            filesStarted++;
            var bucket = bucket(now);
            bucket.started++;
            if (sourceSize != null) {
                sourceBytes += sourceSize;
                bucket.sourceBytes += sourceSize;
            }
        }
        return transfer;
    }

    private static long aligned(long time) {
        return Math.floorDiv(time, BUCKET_MS) * BUCKET_MS;
    }

    private static long retainedFrom(long now) {
        long from = Math.max(STARTED_AT, aligned(now) - (BUCKET_LIMIT - 1) * BUCKET_MS);
        buckets.headMap(aligned(from), false).clear();
        buckets.tailMap(aligned(now), false).clear();
        return from;
    }

    private static Bucket bucket(long now) {
        retainedFrom(now);
        return buckets.computeIfAbsent(aligned(now), ignored -> new Bucket());
    }

    /** Returns current counters and the bounded time buckets as one observation. */
    public static synchronized Snapshot snapshot() {
        long now = System.currentTimeMillis();
        long from = retainedFrom(now);
        return new Snapshot(now, started, started - acknowledged - failed, acknowledged,
                failed, finalAcknowledgements, List.copyOf(recent), filesStarted, filesCompleted,
                filesInterrupted, sourceBytes, from, BUCKET_MS, evictedTransfers,
                transfers.reversed().values().stream().map(Transfer::report).toList(),
                buckets.entrySet().stream().map(entry -> entry.getValue().report(entry.getKey())).toList());
    }
}
