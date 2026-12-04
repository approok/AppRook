package com.approok.core.cluster;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.win32.StdCallLibrary;

/** Measures Windows environment CPU without initializing the PDH counters for every Java process. */
final class WindowsEnvironmentCpu {
	private static final int FILETIME_BYTES = 8;
	private final Kernel32 kernel;
	private long lastTotal = -1;
	private long lastIdle = -1;

	private WindowsEnvironmentCpu(Kernel32 kernel) { this.kernel = kernel; }

	static WindowsEnvironmentCpu open() {
		try {
			var kernel = Native.load("kernel32", Kernel32.class);
			// GetSystemTimes is restricted to the calling thread's primary group on multi-group hosts.
			return kernel.GetActiveProcessorGroupCount() == 1 ? new WindowsEnvironmentCpu(kernel) : null;
		} catch (RuntimeException | LinkageError unavailable) {
			return null;
		}
	}

	Double percent() {
		try (var times = new Memory(FILETIME_BYTES * 3L)) {
			if (kernel.GetSystemTimes(times, times.share(FILETIME_BYTES), times.share(FILETIME_BYTES * 2L)) == 0) return null;
			long idle = times.getLong(0);
			long total = times.getLong(FILETIME_BYTES) + times.getLong(FILETIME_BYTES * 2L);
			long before = lastTotal;
			long idleDelta = idle - lastIdle;
			long totalDelta = total - before;
			lastTotal = total;
			lastIdle = idle;
			return before < 0 || totalDelta <= 0 || idleDelta < 0 || idleDelta > totalDelta ? null
					: (totalDelta - idleDelta) * 100.0 / totalDelta;
		}
	}

	/**
	 * Binds the Windows system-time counters used to sample host CPU activity.
	 */
	interface Kernel32 extends StdCallLibrary {
		short GetActiveProcessorGroupCount();
		int GetSystemTimes(Pointer idle, Pointer kernel, Pointer user);
	}
}
