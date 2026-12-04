package com.approok.core.cluster;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryUsage;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;

import com.approok.core.telemetry.TelemetryConfig;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.sun.management.OperatingSystemMXBean;

/**
 * Latest local resource measurements. Unavailable readings are omitted.
 *
 * @param measuredAt the sample time in epoch milliseconds
 * @param jvm the JVM readings, or {@code null} when absent
 * @param environment the host readings, or {@code null} when absent
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record NodeResourceSample(long measuredAt, Jvm jvm, Environment environment) {
	/**
	 * Process CPU and Java heap, in percent and bytes respectively.
	 *
	 * @param cpuPercent the CPU usage as a percentage, or {@code null} when unavailable
	 * @param heapUsedBytes the JVM heap space in use in bytes, when available
	 * @param heapCommittedBytes the heap space committed to the JVM in bytes, when available
	 * @param heapMaxBytes the maximum JVM heap size in bytes, when available
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record Jvm(Double cpuPercent, Long heapUsedBytes, Long heapCommittedBytes, Long heapMaxBytes) {
	}

	/**
	 * CPU and RAM of the operating environment as seen by the JVM.
	 *
	 * @param cpuPercent the CPU usage as a percentage, or {@code null} when unavailable
	 * @param ramUsedBytes the host RAM in use in bytes, when available
	 * @param ramTotalBytes the host's total RAM in bytes, when available
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record Environment(Double cpuPercent, Long ramUsedBytes, Long ramTotalBytes) {
	}

	/**
	 * Schedules periodic probes and returns a supplier of the latest reading. For a deployment with
	 * an independent stop lifecycle, use {@link #startSampler} to obtain a closeable handle.
	 *
	 * @param settings the settings used to produce this report
	 * @param scheduler the executor used for scheduled work
	 * @return a supplier that reads the latest sample
	 */
	public static Supplier<NodeResourceSample> start(TelemetryConfig.NodeResources settings, ScheduledExecutorService scheduler) {
		return start(settings, scheduler, null);
	}

	/**
	 * Optionally passes each completed reading to the resource history buffer.
	 *
	 * @param settings the settings used to produce this report
	 * @param scheduler the executor used for scheduled work
	 * @param history the optional consumer of completed readings
	 * @return a supplier that reads the latest sample
	 */
	public static Supplier<NodeResourceSample> start(TelemetryConfig.NodeResources settings, ScheduledExecutorService scheduler,
			Consumer<NodeResourceSample> history) {
		return startSampler(settings, scheduler, history);
	}

	/**
	 * Starts sampling for a single deployment. Close the returned handle when that deployment ends.
	 * Closing cancels its timers and discards measurements still being collected.
	 *
	 * @param settings the enabled resource probes and their sampling interval
	 * @param scheduler the scheduler that triggers probe collection
	 * @param history optional consumer of completed measurements
	 * @return a closeable handle for reading the latest sample and stopping this deployment's probes
	 */
	public static Sampler startSampler(TelemetryConfig.NodeResources settings, ScheduledExecutorService scheduler,
			Consumer<NodeResourceSample> history) {
		var sampler = new Sampler(history);
		try {
			sampler.start(settings, scheduler);
			return sampler;
		} catch (RuntimeException | Error failure) {
			sampler.close();
			throw failure;
		}
	}

	/** Owns the periodic probes and exposes the latest measurements of one deployment. */
	public static final class Sampler implements Supplier<NodeResourceSample>, AutoCloseable {
		private final Consumer<NodeResourceSample> history;
		private final List<ScheduledFuture<?>> timers = new ArrayList<>(3);
		private volatile boolean closed;
		private Supplier<NodeResourceSample> readings = () -> null;

		Sampler(Consumer<NodeResourceSample> history) {
			this.history = history;
		}

		private void start(TelemetryConfig.NodeResources settings, ScheduledExecutorService scheduler) {
			if (settings == null || (!settings.jvmEnabled() && !settings.environmentEnabled())) return;
			int interval = settings.sampleIntervalMs();
			boolean windows = System.getProperty("os.name", "").startsWith("Windows");
			var memory = schedule(scheduler, interval, "memory", () -> memory(settings, settings.environmentEnabled() ? operatingSystem() : null,
					() -> ManagementFactory.getMemoryMXBean().getHeapMemoryUsage()));
			Supplier<NodeResourceSample> jvmCpu = () -> null;
			Supplier<NodeResourceSample> environmentCpu = () -> null;
			if (settings.jvmEnabled()) {
				var cpuTime = windows ? new ProcessCpuTime() : null;
				jvmCpu = schedule(scheduler, interval, "jvm-cpu", () -> {
					var os = operatingSystem();
					Double cpu = os == null ? null : cpuTime == null ? percent(read(os::getProcessCpuLoad))
							: cpuTime.percent(read(os::getProcessCpuTime), System.nanoTime(), os.getAvailableProcessors());
					return new NodeResourceSample(System.currentTimeMillis(), new Jvm(cpu, null, null, null), null);
				});
			}
			if (settings.environmentEnabled()) {
				var windowsCounter = new AtomicReference<WindowsEnvironmentCpu>();
				var initialized = new AtomicBoolean(!windows);
				environmentCpu = schedule(scheduler, interval, "environment-cpu", () -> {
					if (initialized.compareAndSet(false, true)) windowsCounter.set(WindowsEnvironmentCpu.open());
					Double cpu = environmentCpu(windowsCounter.get());
					return new NodeResourceSample(System.currentTimeMillis(), null, new Environment(cpu, null, null));
				});
			}
			var jvm = jvmCpu;
			var environment = environmentCpu;
			readings = () -> combine(settings, memory.get(), jvm.get(), environment.get(), System.currentTimeMillis());
		}

		Supplier<NodeResourceSample> schedule(ScheduledExecutorService scheduler, int interval, String kind,
				Supplier<NodeResourceSample> probe) {
			var latest = new AtomicReference<NodeResourceSample>();
			var sampling = new AtomicBoolean();
			timers.add(scheduler.scheduleWithFixedDelay(() -> {
				if (closed || !sampling.compareAndSet(false, true)) return;
				// Each probe can have at most one blocking native call in flight.
				Thread.ofVirtual().name("node-resource-" + kind).start(() -> {
					try {
						if (closed) return;
						var sample = probe.get();
						synchronized (this) {
							if (closed) return;
							latest.set(sample);
						}
						// A slow history reader must not hold the sampler's lifecycle lock.
						if (history != null) history.accept(sample);
					} finally {
						sampling.set(false);
					}
				});
			}, 0, interval, TimeUnit.MILLISECONDS));
			return latest::get;
		}

		@Override public NodeResourceSample get() { return readings.get(); }

		@Override public synchronized void close() {
			closed = true;
			for (var timer : timers) timer.cancel(false);
			timers.clear();
		}
	}

	private static OperatingSystemMXBean operatingSystem() {
		return read(() -> ManagementFactory.getOperatingSystemMXBean() instanceof OperatingSystemMXBean bean ? bean : null);
	}

	private static Double environmentCpu(WindowsEnvironmentCpu windowsCounter) {
		if (windowsCounter != null) return read(windowsCounter::percent);
		var os = operatingSystem();
		return os == null ? null : percent(read(os::getCpuLoad));
	}

	static NodeResourceSample sample(TelemetryConfig.NodeResources settings, OperatingSystemMXBean os,
			Supplier<MemoryUsage> heapUsage) {
		var memory = memory(settings, os, heapUsage);
		Double jvm = !settings.jvmEnabled() || os == null ? null : percent(read(os::getProcessCpuLoad));
		Double environment = !settings.environmentEnabled() || os == null ? null : percent(read(os::getCpuLoad));
		return combine(settings, memory,
				new NodeResourceSample(memory.measuredAt(), new Jvm(jvm, null, null, null), null),
				new NodeResourceSample(memory.measuredAt(), null, new Environment(environment, null, null)), memory.measuredAt());
	}

	private static NodeResourceSample memory(TelemetryConfig.NodeResources settings, OperatingSystemMXBean os,
			Supplier<MemoryUsage> heapUsage) {
		Jvm jvm = null;
		if (settings.jvmEnabled()) {
			var heap = read(heapUsage);
			jvm = new Jvm(null, heap == null ? null : bytes(heap.getUsed()), heap == null ? null : bytes(heap.getCommitted()),
					heap == null ? null : bytes(heap.getMax()));
		}
		Environment environment = null;
		if (settings.environmentEnabled()) {
			Long total = os == null ? null : bytes(read(os::getTotalMemorySize));
			Long free = os == null ? null : bytes(read(os::getFreeMemorySize));
			Long used = total != null && free != null && free <= total ? total - free : null;
			environment = new Environment(null, used, total);
		}
		return new NodeResourceSample(System.currentTimeMillis(), jvm, environment);
	}

	private static NodeResourceSample combine(TelemetryConfig.NodeResources settings, NodeResourceSample memory,
			NodeResourceSample jvmCpu, NodeResourceSample environmentCpu, long now) {
		long after = now - 3L * settings.sampleIntervalMs();
		long measuredAt = Math.max(stamp(memory, after), Math.max(stamp(jvmCpu, after), stamp(environmentCpu, after)));
		if (measuredAt == 0) return null;
		var heap = stamp(memory, after) == 0 ? null : memory.jvm();
		var ram = stamp(memory, after) == 0 ? null : memory.environment();
		var jvm = settings.jvmEnabled() ? new Jvm(stamp(jvmCpu, after) == 0 ? null : jvmCpu.jvm().cpuPercent(),
				heap == null ? null : heap.heapUsedBytes(), heap == null ? null : heap.heapCommittedBytes(), heap == null ? null : heap.heapMaxBytes()) : null;
		var environment = settings.environmentEnabled() ? new Environment(stamp(environmentCpu, after) == 0 ? null : environmentCpu.environment().cpuPercent(),
				ram == null ? null : ram.ramUsedBytes(), ram == null ? null : ram.ramTotalBytes()) : null;
		return new NodeResourceSample(measuredAt, jvm, environment);
	}

	private static long stamp(NodeResourceSample sample, long after) {
		return sample != null && sample.measuredAt() >= after ? sample.measuredAt() : 0;
	}

	/** Windows process counters use process CPU time to avoid PDH process-instance enumeration. */
	static final class ProcessCpuTime {
		private long previousCpu = -1;
		private long previousTime;

		Double percent(Long cpu, long now, int processors) {
			long before = previousCpu;
			long elapsed = now - previousTime;
			previousCpu = cpu == null ? -1 : cpu;
			previousTime = now;
			if (before < 0 || previousCpu < before || elapsed <= 0 || processors <= 0) return null;
			return Math.min(100, (previousCpu - before) * 100.0 / elapsed / processors);
		}
	}

	private static Double percent(Double ratio) {
		return ratio != null && ratio >= 0 && ratio <= 1 ? ratio * 100 : null;
	}

	private static Long bytes(Long size) {
		return size != null && size >= 0 ? size : null;
	}

	private static <T> T read(Supplier<T> measurement) {
		try {
			return measurement.get();
		} catch (RuntimeException unavailable) {
			return null;
		}
	}
}
