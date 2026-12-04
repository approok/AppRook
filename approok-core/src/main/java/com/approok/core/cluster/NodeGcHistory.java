package com.approok.core.cluster;

import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.List;
import java.util.TreeMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import com.approok.core.telemetry.ResourceHistoryConfig;

import jdk.jfr.Event;
import jdk.jfr.FlightRecorder;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import jdk.jfr.consumer.RecordingStream;

/**
 * Collects JVM garbage-collection pauses and tracks which whole seconds the
 * event stream covered. Read it through {@link #report(long)} when you need
 * to distinguish a quiet interval from a gap in collection. Close the history
 * when the node shuts down.
 */
public final class NodeGcHistory implements AutoCloseable {
	private static final long SECOND = 1000L;
	private static final long SETTLE_MS = 4000;
	private static final long MAX_HEARTBEAT_GAP_MS = 4000;
	private static final int MAX_UNSETTLED = 16;
	private final int capacity;
	private final ArrayDeque<Slice> ready = new ArrayDeque<>();
	private final TreeMap<Long, Totals> unsettled = new TreeMap<>();
	private volatile State state;
	private long sequence;
	private long acknowledged;
	private Loss loss;
	private long lastHeartbeat = -1;
	private long nextSecond = -1;
	private long observedThrough = -1;
	private AutoCloseable recording;

	NodeGcHistory(int capacity, State state) {
		this.capacity = capacity;
		this.state = state;
	}

	/**
	 * Starts pause collection when enabled. If the JVM cannot supply the JFR
	 * events or the stream cannot start, the returned history reports that state.
	 *
	 * @param history the resource-history settings, or {@code null} for the default GC settings
	 * @param scheduler the executor used to schedule stream heartbeats
	 * @return the node-local history to close during shutdown
	 */
	public static NodeGcHistory start(ResourceHistoryConfig history, ScheduledExecutorService scheduler) {
		var config = history == null ? ResourceHistoryConfig.Gc.DEFAULT : history.gc();
		var result = new NodeGcHistory(config.maxPendingSlices(), config.enabled() ? State.WAITING : State.DISABLED);
		if (config.enabled()) {
			try {
				result.recording = Recorder.open(result, config, scheduler);
				if (result.recording == null) result.state = State.UNSUPPORTED;
			} catch (LinkageError unsupported) {
				result.state = State.UNSUPPORTED;
			} catch (RuntimeException unavailable) {
				result.state = State.UNAVAILABLE;
			}
		}
		return result;
	}

	synchronized void pause(long endMs, long nanos) {
		if (endMs < 0 || nanos < 0) return;
		long start = second(endMs);
		if (start < nextSecond) {
			publish(start, 0, new Totals(1, nanos, nanos));
			return;
		}
		unsettled.merge(start, new Totals(1, nanos, nanos), Totals::add);
		if (unsettled.size() > MAX_UNSETTLED) {
			var first = unsettled.pollFirstEntry();
			publish(first.getKey(), 0, first.getValue());
		}
	}

	synchronized void heartbeat(long atMs) {
		if (lastHeartbeat < 0 || atMs <= lastHeartbeat || atMs - lastHeartbeat > MAX_HEARTBEAT_GAP_MS) {
			breakCoverage();
			nextSecond = Math.max(observedThrough, second(atMs) + SECOND);
		}
		lastHeartbeat = atMs;
		long through = second(atMs - SETTLE_MS);
		while (nextSecond < through) {
			publish(nextSecond, 1, unsettled.remove(nextSecond));
			nextSecond += SECOND;
			observedThrough = nextSecond;
			state = State.OBSERVING;
		}
	}

	synchronized void breakCoverage() {
		unsettled.forEach((start, totals) -> publish(start, 0, totals));
		unsettled.clear();
		lastHeartbeat = -1;
		if (state == State.OBSERVING) state = State.WAITING;
	}

	private static long second(long value) { return Math.floorDiv(value, SECOND) * SECOND; }

	private void publish(long start, int observedSeconds, Totals totals) {
		var value = totals == null ? new Totals(0, 0, 0) : totals;
		if (ready.size() == capacity) {
			var evicted = ready.removeFirst();
			if (evicted.sequence() > acknowledged && evicted.observedSeconds() == 0) {
				var affected = new Loss(evicted.startMs(), evicted.startMs() + SECOND);
				loss = loss == null ? affected : loss.include(affected);
			}
		}
		ready.addLast(new Slice(++sequence, start, observedSeconds, value.count(), value.totalNanos(), value.maxNanos()));
	}

	/**
	 * Returns retained slices after the cursor and acknowledges that cursor
	 * when it is within the produced sequence range.
	 *
	 * @param after the last sequence already read, or zero for the first report
	 * @return the available slices, stream state, and any recorded loss
	 */
	public synchronized Report report(long after) {
		if (after <= sequence) acknowledged = Math.max(acknowledged, after);
		long first = ready.isEmpty() ? 0 : ready.getFirst().sequence();
		State current = state == State.OBSERVING && System.currentTimeMillis() - lastHeartbeat > 10_000 ? State.WAITING : state;
		return new Report(current, first, sequence, ready.stream().filter(slice -> slice.sequence() > after).toList(), loss);
	}

	/**
	 * Stops recording and cancels its heartbeat task. A close failure moves
	 * the reported state to {@link State#UNAVAILABLE}.
	 */
	@Override public void close() {
		var current = recording;
		recording = null;
		if (current != null) {
			try { current.close(); }
			catch (Exception ignored) { state = State.UNAVAILABLE; }
		}
	}

	/**
	 * Indicates whether the JVM pause stream is configured, available, and
	 * currently providing whole-second coverage.
	 */
	public enum State {
		/**
		 * Pause collection is turned off.
		 */
		DISABLED,
		/**
		 * The JVM does not provide the required pause stream.
		 */
		UNSUPPORTED,
		/**
		 * The pause stream could not start or has stopped.
		 */
		UNAVAILABLE,
		/**
		 * The stream has yet to confirm whole-second coverage.
		 */
		WAITING,
		/**
		 * The stream is providing whole-second coverage.
		 */
		OBSERVING
	}
	/**
	 * Summarizes pauses for one second. A slice with zero observed seconds can
	 * still carry pause measurements outside confirmed stream coverage.
	 *
	 * @param sequence the node-local sequence assigned when the slice was published
	 * @param startMs the start of the second in epoch milliseconds
	 * @param observedSeconds one for confirmed coverage, or zero otherwise
	 * @param count the number of pauses in the slice
	 * @param totalNanos the sum of the pause durations in nanoseconds
	 * @param maxNanos the longest pause in nanoseconds
	 */
	public record Slice(long sequence, long startMs, int observedSeconds, long count, long totalNanos, long maxNanos) {}
	/**
	 * Marks a time range affected by the eviction of unacknowledged pause
	 * readings outside confirmed coverage.
	 *
	 * @param fromMs the start of the affected range in epoch milliseconds, inclusive
	 * @param toMs the end of the affected range in epoch milliseconds, exclusive
	 */
	public record Loss(long fromMs, long toMs) {
		/**
		 * Combines two loss ranges into one that covers both.
		 *
		 * @param other the other range, or {@code null} to keep this range
		 * @return the combined range
		 */
		public Loss include(Loss other) {
			return other == null ? this : new Loss(Math.min(fromMs, other.fromMs), Math.max(toMs, other.toMs));
		}
	}
	/**
	 * A poll response for the node's JVM pause stream. Use the latest sequence
	 * as the cursor for the next request.
	 *
	 * @param state the current stream state
	 * @param firstSequence the oldest retained sequence, or zero when empty
	 * @param lastSequence the latest sequence assigned to a slice
	 * @param slices retained slices after the requested cursor
	 * @param loss the recorded loss range, or {@code null} when none was recorded
	 */
	public record Report(State state, long firstSequence, long lastSequence, List<Slice> slices, Loss loss) {
		/**
		 * Creates a pause report without a recorded loss range.
		 *
		 * @param state the current stream state
		 * @param firstSequence the oldest retained sequence, or zero when empty
		 * @param lastSequence the latest sequence assigned to a slice
		 * @param slices retained slices included in this report
		 */
		public Report(State state, long firstSequence, long lastSequence, List<Slice> slices) { this(state, firstSequence, lastSequence, slices, null); }
	}
	/**
	 * Accumulates pause counts and durations before the sampler publishes a slice.
	 */
	private record Totals(long count, long totalNanos, long maxNanos) {
		Totals add(Totals other) {
			return new Totals(count + other.count(), totalNanos + other.totalNanos(), Math.max(maxNanos, other.maxNanos()));
		}
	}

	/** Isolate JFR linkage so a JVM image without it can still serve the other gauges. */
	private static final class Recorder {
		private static final String PAUSE = "jdk.GCPhasePause";
		private static final AtomicLong IDS = new AtomicLong();

		static AutoCloseable open(NodeGcHistory target, ResourceHistoryConfig.Gc config, ScheduledExecutorService scheduler) {
			if (!FlightRecorder.isAvailable() || FlightRecorder.getFlightRecorder().getEventTypes().stream().noneMatch(type -> PAUSE.equals(type.getName()))
					|| ManagementFactory.getGarbageCollectorMXBeans().stream().anyMatch(bean -> bean.getName().contains("Epsilon"))) return null;
			var stream = new RecordingStream();
			try {
				long id = IDS.incrementAndGet();
				stream.setMaxAge(Duration.ofSeconds(30));
				stream.setMaxSize(config.maxRecordingBytes());
				stream.enable(PAUSE).withoutThreshold().withoutStackTrace();
				stream.enable("jdk.DataLoss").withoutStackTrace();
				stream.enable(Heartbeat.class).withoutStackTrace();
				stream.onEvent(PAUSE, event -> target.pause(event.getEndTime().toEpochMilli(), event.getDuration().toNanos()));
				stream.onEvent("jdk.DataLoss", event -> target.breakCoverage());
				stream.onEvent(Heartbeat.TYPE, event -> {
					if (event.getLong("source") == id) target.heartbeat(event.getEndTime().toEpochMilli());
				});
				stream.onClose(() -> target.state = State.UNAVAILABLE);
				stream.onError(failure -> {
					target.breakCoverage();
					target.state = State.UNAVAILABLE;
					stream.close();
				});
				stream.startAsync();
				var timer = scheduler.scheduleAtFixedRate(() -> {
					if (target.state == State.UNAVAILABLE) return;
					var marker = new Heartbeat();
					marker.source = id;
					marker.commit();
				}, 0, SECOND, TimeUnit.MILLISECONDS);
				return () -> { timer.cancel(false); stream.close(); };
			} catch (RuntimeException | LinkageError failure) {
				stream.close();
				throw failure;
			}
		}
	}

	/**
	 * Marks progress through the JFR stream so the sampler can confirm which whole
	 * seconds it observed.
	 */
	@Name(Heartbeat.TYPE)
	@StackTrace(false)
	private static final class Heartbeat extends Event {
		private static final String TYPE = "com.approok.GcHistoryHeartbeat";
		long source;
	}
}
