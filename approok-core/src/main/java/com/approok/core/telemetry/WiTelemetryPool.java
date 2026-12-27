package com.approok.core.telemetry;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;
import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.json.JsonObject;

/**
 * Queues samples locally and drains them in batches to the configured collector address.
 * Once the queue reaches its limit, new samples can be dropped. Schedule one periodic
 * flush per pool and stop it on shutdown.
 */
public class WiTelemetryPool {

	private final Context context;
	private final WiTelemetryConfig config;
	private final ArrayDeque<Pending> queue = new ArrayDeque<>();
	private final AtomicLong seq = new AtomicLong(0);
	private final long maxBatchBytes;
	private final long maxPendingBytes;
	private long pendingBytes;
	private final long[] drops = new long[DropReason.values().length];
	private long lastDroppedAt;
	private long lastSubmittedAt;
	private long submittedRecords;
	private int peakPendingRecords;
	private volatile long flushTimerId = -1;

	/**
	 * Keeps an encoded telemetry record and its accounting data until submission.
	 */
	private record Pending(WiTelemetryMessage message, int bytes) {}
	/**
	 * Identifies the stage where a telemetry record was dropped.
	 */
	private enum DropReason { QUEUE_RECORDS, QUEUE_BYTES, BATCH_BYTES, RECORD_ENCODING, BATCH_ENCODING, SUBMISSION }

	/**
	 * Summarizes the telemetry queue, delivery counters, and drops.
	 *
	 * @param pendingRecords the number of records waiting to be sent
	 * @param pendingBytes the current encoded size of queued records in bytes, when available
	 * @param peakPendingRecords the highest number of records waiting at once
	 * @param submittedRecords the total number of records submitted
	 * @param lastSubmittedAt the time of the most recent submission, when available
	 * @param lastDroppedAt the time of the most recent drop, when available
	 * @param drops the breakdown of records dropped by the producer
	 */
	public record State(int pendingRecords, Long pendingBytes, int peakPendingRecords, long submittedRecords,
			Long lastSubmittedAt, Long lastDroppedAt, Drops drops) {}
	/**
	 * Breaks dropped telemetry down by the point in the producer pipeline where it was discarded.
	 *
	 * @param queueRecords the number of records dropped because the queue reached its record limit
	 * @param queueBytes the number of records dropped because the queue reached its byte limit
	 * @param batchBytes the number of records dropped because they exceeded the batch byte limit
	 * @param recordEncoding the number of records dropped when their encoding failed
	 * @param batchEncoding the number of records dropped when batch encoding failed
	 * @param submission the number of records dropped after a submit failure
	 */
	public record Drops(long queueRecords, long queueBytes, long batchBytes, long recordEncoding, long batchEncoding, long submission) {}

	/**
	 * Snapshot kept outside the event queue. Submission has no delivery acknowledgement.
	 *
	 * @return the current producer queue and drop statistics
	 */
	public State health() {
		synchronized (queue) {
			return new State(queue.size(), maxBatchBytes == Long.MAX_VALUE && maxPendingBytes == Long.MAX_VALUE ? null : pendingBytes,
					peakPendingRecords, submittedRecords, lastSubmittedAt == 0 ? null : lastSubmittedAt,
					lastDroppedAt == 0 ? null : lastDroppedAt, new Drops(dropped(DropReason.QUEUE_RECORDS), dropped(DropReason.QUEUE_BYTES),
							dropped(DropReason.BATCH_BYTES), dropped(DropReason.RECORD_ENCODING), dropped(DropReason.BATCH_ENCODING), dropped(DropReason.SUBMISSION)));
		}
	}

	private long dropped(DropReason reason) { return drops[reason.ordinal()]; }
	private void drop(DropReason reason, int count) {
		synchronized (queue) {
			int index = reason.ordinal();
			drops[index] += Math.min(count, Long.MAX_VALUE - drops[index]);
			lastDroppedAt = System.currentTimeMillis();
		}
	}

	/**
	 * Creates a telemetry pool with the supplied context and configuration.
	 *
	 * @param context context for this operation
	 * @param config settings to use
	 */
	public WiTelemetryPool(Context context, WiTelemetryConfig config) {
		this.context = Objects.requireNonNull(context, "context");
		this.config = config != null ? config : new WiTelemetryConfig();
		this.maxBatchBytes = this.config.getMaxBatchBytes();
		this.maxPendingBytes = this.config.getMaxPendingBytes();
	}

	/** {@return the configuration} */
	public WiTelemetryConfig getConfig() {
		return config;
	}

	long maxBatchBytes() { return maxBatchBytes; }
	long maxPendingBytes() { return maxPendingBytes; }

	/** Schedules periodic flushes with an interval of at least 100 milliseconds. */
	public void start() {
		// periodic flush; keep simple for now
		long interval = Math.max(100, config.getFlushIntervalMs());
		flushTimerId = context.periodic(t -> flush(null), interval, interval);
	}

	/** Cancels the most recently scheduled flush timer. Pending samples stay in the queue. */
	public void stop() {
		try {
			if (flushTimerId >= 0) {
				context.cancel(flushTimerId);
			}
		} catch (Exception ignore) {
		}
	}

	/**
	 * Offers a telemetry sample from the calling thread. Keep the payload stable during
	 * this call. The queued sample has its own copy of the payload.
	 * @param id application sample identifier
	 * @param type telemetry classification
	 * @param payload sample fields
	 */
	public void publish(String id, WiTelemetryType type, JsonObject payload) {
		try {
			if (!config.allows(type)) return;

			WiTelemetryMessage msg = new WiTelemetryMessage()
					.setId(id)
					.setType(type)
					.setSourceNodeId(context.id())
					.setSourceNodeName(context.name())
					.setTimestamp(System.currentTimeMillis())
					.setSeq(seq.incrementAndGet())
					.setPayload(WiTelemetryJson.snapshotPayload(payload));

			int bytes = maxBatchBytes == Long.MAX_VALUE && maxPendingBytes == Long.MAX_VALUE
				? 0 : AppRookTelemetryJson.recordSizeBytes(msg);
			synchronized (queue) {
				if (bytes >= maxBatchBytes) drop(DropReason.BATCH_BYTES, 1);
				else if (queue.size() >= config.getMaxPoolSize()) drop(DropReason.QUEUE_RECORDS, 1);
				else if (bytes > maxPendingBytes - pendingBytes) drop(DropReason.QUEUE_BYTES, 1);
				else {
					queue.addLast(new Pending(msg, bytes));
					pendingBytes += bytes;
					peakPendingRecords = Math.max(peakPendingRecords, queue.size());
				}
			}
		} catch (Exception ignore) {
			drop(DropReason.RECORD_ENCODING, 1);
		}
	}

	/**
	 * Drains at most one batch and submits it to the EventBus. The callback reports local
	 * submission and serialization. The EventBus publish supplies no collector acknowledgement.
	 * @param handler result callback, or null to ignore the outcome
	 */
	public void flush(Handler<AsyncResult<Void>> handler) {
		WiTelemetryBatch batch = null;
		DropReason failureReason = DropReason.BATCH_ENCODING;
		AsyncResult<Void> result;
		try {
			batch = drainBatch();
			if (batch != null) {
				Buffer body = AppRookTelemetryJson.encodeBatch(batch);
				EventBusMessage eb;
				try {
					if (body.length() > maxBatchBytes) {
						failureReason = DropReason.BATCH_BYTES;
						throw new IllegalStateException("Telemetry batch exceeds its configured byte limit");
					}
					eb = new EventBusMessage(body);
				} finally {
					body.release();
				}
				eb.setTopic(config.getCollectorAddress());
				failureReason = DropReason.SUBMISSION;
				context.eventBus().publish(eb);
				synchronized (queue) {
					submittedRecords += Math.min(batch.getMessages().size(), Long.MAX_VALUE - submittedRecords);
					lastSubmittedAt = System.currentTimeMillis();
				}
			}
			result = Future.succeededFuture();
		} catch (Exception e) {
			if (batch != null) drop(failureReason, batch.getMessages().size());
			result = Future.failedFuture(e);
		}
		if (handler != null) handler.handle(result);
	}

	private WiTelemetryBatch drainBatch() {
		synchronized (queue) {
			if (queue.isEmpty()) return null;
			var batch = new WiTelemetryBatch().setBatchId(UUID.randomUUID().toString())
					.setSourceNodeId(context.id()).setCreatedAt(System.currentTimeMillis());
			long remainingBytes = maxBatchBytes;
			if (maxBatchBytes != Long.MAX_VALUE) {
			Buffer empty = AppRookTelemetryJson.encodeBatch(batch);
				try {
					remainingBytes -= empty.length();
				} finally {
					empty.release();
				}
			}

			int batchSize = Math.max(1, config.getFlushBatchSize());
			List<WiTelemetryMessage> messages = new ArrayList<>(Math.min(batchSize, 256));
			while (!queue.isEmpty() && messages.size() < batchSize) {
				Pending next = queue.getFirst();
				// The empty envelope includes both array brackets. Subsequent records add a comma.
				long wireBytes = next.bytes() + (messages.isEmpty() ? 0L : 1L);
				if (wireBytes > remainingBytes && !messages.isEmpty()) break;
				pendingBytes -= queue.removeFirst().bytes();
				if (wireBytes <= remainingBytes) {
					messages.add(next.message());
					remainingBytes -= wireBytes;
				} else drop(DropReason.BATCH_BYTES, 1);
			}
			return messages.isEmpty() ? null : batch.setMessages(messages);
		}
	}
}
