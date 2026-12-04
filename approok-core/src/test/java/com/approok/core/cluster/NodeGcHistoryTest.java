package com.approok.core.cluster;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.core.telemetry.ResourceHistoryConfig;

import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordingFile;

class NodeGcHistoryTest {
	private static final long BASE = 1_800_000_000_000L;

	@Test
	void coverageSettlesAndBoundedCursorReportsTheGap() {
		var history = new NodeGcHistory(2, NodeGcHistory.State.WAITING);
		history.heartbeat(BASE + 100);
		history.pause(BASE + 1_300, 120_000);
		for (int second = 1; second <= 7; second++) history.heartbeat(BASE + second * 1000 + 100);
		var report = history.report(0);
		assertEquals(2, report.slices().size());
		assertEquals(new NodeGcHistory.Slice(1, BASE + 1000, 1, 1, 120_000, 120_000), report.slices().getFirst());
		assertEquals(new NodeGcHistory.Slice(2, BASE + 2000, 1, 0, 0, 0), report.slices().getLast());
		history.pause(BASE + 1_600, 200_000);
		report = history.report(0);
		assertEquals(2, report.firstSequence());
		assertEquals(List.of(new NodeGcHistory.Slice(3, BASE + 1000, 0, 1, 200_000, 200_000)), history.report(2).slices());
		history.breakCoverage();
		history.heartbeat(BASE + 14_100);
		for (int second = 15; second <= 20; second++) history.heartbeat(BASE + second * 1000 + 100);
		assertEquals(BASE + 15000, history.report(3).slices().getFirst().startMs());
	}

	@Test
	void evictionOfUnacknowledgedLatePausesReportsTheirOldRange() {
		var history = new NodeGcHistory(2, NodeGcHistory.State.WAITING);
		for (int second = 0; second <= 7; second++) history.heartbeat(BASE + second * 1000 + 100);
		history.report(2);
		history.pause(BASE + 1500, 150_000);
		history.heartbeat(BASE + 8100);
		history.heartbeat(BASE + 9100);
		assertEquals(new NodeGcHistory.Loss(BASE + 1000, BASE + 2000), history.report(2).loss());
	}

	@Test
	void concurrentCollectorMatchesTopLevelJfrPauses(@TempDir Path directory) throws Exception {
		runFixture(directory, "zgc", "-XX:+UseZGC");
	}

	@Test
	void noOpCollectorIsReportedAsUnsupported(@TempDir Path directory) throws Exception {
		runFixture(directory, "unsupported", "-XX:+UnlockExperimentalVMOptions", "-XX:+UseEpsilonGC");
	}

	private static void runFixture(Path directory, String mode, String... flags) throws Exception {
		var executable = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
		var command = new java.util.ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", executable).toString(), "-Xmx128m"));
		command.addAll(List.of(flags));
		command.addAll(List.of("-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
				NodeGcHistoryTest.class.getName(), mode, directory.toString()));
		Path log = directory.resolve("fixture.log");
		var child = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
		try {
			assertTrue(child.waitFor(40, TimeUnit.SECONDS), "Isolated JFR fixture timed out");
			assertEquals(0, child.exitValue(), () -> {
				try { return Files.readString(log); }
				catch (java.io.IOException failure) { return failure.getMessage(); }
			});
			System.out.print(Files.readString(log));
		} finally {
			if (child.isAlive()) child.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
		}
	}

	public static void main(String[] args) throws Exception {
		var config = new ResourceHistoryConfig(true, null, 1000, 4, 65536, 30, 20, ResourceHistoryConfig.DEFAULT_TIERS,
				new ResourceHistoryConfig.Gc(true, 60, 8L * 1024 * 1024));
		try (var scheduler = Executors.newSingleThreadScheduledExecutor(); var history = NodeGcHistory.start(config, scheduler)) {
			if ("unsupported".equals(args[0])) {
				assertEquals(NodeGcHistory.State.UNSUPPORTED, history.report(0).state());
				assertTrue(history.report(0).slices().isEmpty());
				return;
			}
			Path file = Path.of(args[1], "collector-reference.jfr");
			try (var reference = new Recording()) {
				reference.enable("jdk.GarbageCollection").withoutThreshold();
				reference.enable("jdk.GCPhasePause").withoutThreshold();
				reference.enable("jdk.GCPhasePauseLevel1").withoutThreshold();
				reference.start();
				long from = (System.currentTimeMillis() / 1000 + 4) * 1000;
				waitUntil(from);
				for (int cycle = 0; cycle < 4; cycle++) {
					System.gc();
					Thread.sleep(Duration.ofMillis(250));
				}
				long to = (System.currentTimeMillis() / 1000 + 1) * 1000;
				waitUntil(to + 8000);
				reference.stop();
				reference.dump(file);
				var events = RecordingFile.readAllEvents(file).stream().filter(e -> e.getEndTime().toEpochMilli() >= from
						&& e.getEndTime().toEpochMilli() < to).toList();
				var pauses = events.stream().filter(e -> "jdk.GCPhasePause".equals(e.getEventType().getName())).toList();
				long actualNanos = pauses.stream().mapToLong(e -> e.getDuration().toNanos()).sum();
				long cycleNanos = events.stream().filter(e -> "jdk.GarbageCollection".equals(e.getEventType().getName()))
						.mapToLong(e -> e.getDuration().toNanos()).sum();
				var emitted = history.report(0).slices().stream().filter(s -> s.startMs() >= from && s.startMs() < to).toList();
				assertTrue(pauses.size() > 0 && actualNanos > 0 && cycleNanos > actualNanos);
				assertEquals(pauses.size(), emitted.stream().mapToLong(NodeGcHistory.Slice::count).sum());
				assertEquals(actualNanos, emitted.stream().mapToLong(NodeGcHistory.Slice::totalNanos).sum());
				assertEquals(pauses.stream().mapToLong(e -> e.getDuration().toNanos()).max().orElseThrow(),
						emitted.stream().mapToLong(NodeGcHistory.Slice::maxNanos).max().orElseThrow());
				assertEquals((to - from) / 1000, emitted.stream().mapToInt(NodeGcHistory.Slice::observedSeconds).sum());
				System.out.printf("ZGC top-level pauses %d, %.6f ms; concurrent cycles %.6f ms%n", pauses.size(),
						actualNanos / 1e6, cycleNanos / 1e6);
			}
		}
	}

	private static void waitUntil(long at) throws InterruptedException {
		Thread.sleep(Duration.ofMillis(Math.max(0, at - System.currentTimeMillis())));
	}
}
