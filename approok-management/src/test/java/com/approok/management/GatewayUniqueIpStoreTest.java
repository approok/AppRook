package com.approok.management;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.core.telemetry.GatewayUniqueIpConfig;
import com.approok.core.traffic.GatewaySourceHistory.Entry;
import com.approok.core.traffic.GatewaySourceHistory.Grain;
import com.approok.core.traffic.GatewaySourceHistory.Period;
import com.approok.core.traffic.GatewaySourceHistory.Profile;
import com.approok.core.traffic.GatewaySourceHistory.Report;

class GatewayUniqueIpStoreTest {
	private static final long NOW = Instant.parse("2026-04-01T03:00:00Z").toEpochMilli();
	private static final String KEY_A = "2".repeat(32);
	private static final String KEY_B = "3".repeat(32);
	private static final Period MARCH = Period.parse(Grain.MONTHLY, "2026-03", ZoneId.of("UTC"));
	private static final GatewayUniqueIpService.Poll READY = new GatewayUniqueIpService.Poll("ok", 0, List.of());

	@Test
	void replaysAndReopensACommittedCheckpoint(@TempDir Path directory) throws Exception {
		var cfg = config(directory, 512 * 1024);
		var reports = List.of(report("node-a", "gateway-a", entry(MARCH, "UTC", KEY_A, 1)),
				report("node-b", "gateway-b", entry(MARCH, "UTC", KEY_A, 1)));
		try (var storage = new GatewayUniqueIpStore(cfg, "demo")) {
			storage.ingest(reports, NOW);
			storage.ingest(reports, NOW);
			assertThrows(IOException.class, () -> new GatewayUniqueIpStore(cfg, "demo"));
		}
		try (var restarted = new GatewayUniqueIpStore(cfg, "demo")) {
			var result = read(cfg, restarted, null);
			assertEquals(1L, result.estimate());
			assertEquals("ok", result.status());
			assertEquals(2, result.observedGateways());
			assertEquals(1L, read(cfg, restarted, "gateway-a").estimate());
		}
		assertThrows(IOException.class, () -> new GatewayUniqueIpStore(cfg, "other"));
	}

	@Test
	void rejectsMismatchedKeyAndCalendarProfilesWithoutDiscardingIndividualEstimates(@TempDir Path directory) throws Exception {
		var cfg = config(directory, 512 * 1024);
		try (var storage = new GatewayUniqueIpStore(cfg, "demo")) {
			storage.ingest(List.of(report("node-a", "gateway-a", entry(MARCH, "UTC", KEY_A, 1)),
					report("node-b", "gateway-b", entry(MARCH, "UTC", KEY_B, 1))), NOW);
			assertEquals("incompatible", read(cfg, storage, null).status());
			assertNull(read(cfg, storage, null).estimate());
			assertEquals(1L, read(cfg, storage, "gateway-b").estimate());
			var localMarch = Period.parse(Grain.MONTHLY, "2026-03", ZoneId.of("Europe/Istanbul"));
			storage.ingest(List.of(report("node-c", "gateway-c", entry(localMarch, "Europe/Istanbul", KEY_A, 1))), NOW);
			assertEquals("incompatible", read(cfg, storage, "gateway-c").status());
		}
	}

	@Test
	void preservesCommittedRowsOnBudgetRejectionAndExpiresThemByCalendar(@TempDir Path directory) throws Exception {
		var cfg = config(directory, 64 * 1024);
		try (var storage = new GatewayUniqueIpStore(cfg, "demo")) {
			storage.ingest(List.of(report("node-a", "gateway-a", entry(MARCH, "UTC", KEY_A, 1))), NOW);
			var extra = java.util.stream.IntStream.range(0, 8)
					.mapToObj(i -> report("node-" + i, "gateway-" + i, entry(MARCH, "UTC", KEY_A, i + 2))).toList();
			assertThrows(GatewayUniqueIpStore.BudgetExceeded.class, () -> storage.ingest(extra, NOW));
			assertEquals(1L, read(cfg, storage, null).estimate());
			storage.ingest(List.of(), Instant.parse("2026-05-01T00:00:00Z").toEpochMilli());
			assertEquals("missing", read(cfg, storage, null).status());
			assertFalse(Files.exists(directory.resolve("gateway-unique-ip.pending")));
		}
	}

	@Test
	void treatsAnUnobservedRestartIntervalAsPartial(@TempDir Path directory) throws Exception {
		var cfg = config(directory, 512 * 1024);
		var before = entry(MARCH, "UTC", KEY_A, 1);
		var start = new Entry(MARCH, before.profile(), MARCH.fromMs(), MARCH.fromMs() + 1, false, before.registers());
		var after = new Entry(MARCH, before.profile(), MARCH.fromMs() + 2, MARCH.toMs(), false, before.registers());
		try (var storage = new GatewayUniqueIpStore(cfg, "demo")) {
			storage.ingest(List.of(report("before", "gateway", start), report("after", "gateway", after)), NOW);
			var result = read(cfg, storage, null);
			assertEquals("partial", result.status());
			assertEquals(1L, result.estimate());
		}
	}

	@Test
	void marksAClosedClusterPeriodPartialWhenAnotherGatewayCannotBeObserved(@TempDir Path directory) throws Exception {
		var cfg = config(directory, 512 * 1024);
		try (var storage = new GatewayUniqueIpStore(cfg, "demo")) {
			storage.ingest(List.of(report("node-a", "gateway-a", entry(MARCH, "UTC", KEY_A, 1))), NOW);
			var polling = new GatewayUniqueIpService.Poll("partial", 2, List.of(
					new GatewayUniqueIpService.Source("node-a", "gateway-a", true, false, true),
					new GatewayUniqueIpService.Source("node-b", null, false, false, false)));
			var cluster = GatewayUniqueIpService.summarize(cfg, MARCH, null, storage.forPeriod(MARCH, null), polling, NOW);
			assertEquals("partial", cluster.status());
			assertEquals(1, cluster.observedGateways());
			assertEquals(2, cluster.expectedGateways());
			var gateway = GatewayUniqueIpService.summarize(cfg, MARCH, "gateway-a", storage.forPeriod(MARCH, "gateway-a"), polling, NOW);
			assertEquals("ok", gateway.status());
		}
	}

	@Test
	void keepsThePriorCheckpointWhenReplacementCannotBeWritten(@TempDir Path directory) throws Exception {
		var cfg = config(directory, 512 * 1024);
		try (var storage = new GatewayUniqueIpStore(cfg, "demo")) {
			storage.ingest(List.of(report("node-a", "gateway-a", entry(MARCH, "UTC", KEY_A, 1))), NOW);
			Path pending = Files.createDirectory(directory.resolve("gateway-unique-ip.pending"));
			Path blocker = Files.writeString(pending.resolve("blocker"), "test");
			try {
				assertThrows(IOException.class, () -> storage.ingest(
						List.of(report("node-b", "gateway-b", entry(MARCH, "UTC", KEY_A, 2))), NOW));
				assertEquals(1L, read(cfg, storage, null).estimate());
			} finally {
				Files.delete(blocker);
				Files.delete(pending);
			}
		}
		try (var restarted = new GatewayUniqueIpStore(cfg, "demo")) {
			assertEquals(1L, read(cfg, restarted, null).estimate());
		}
	}

	private static GatewayUniqueIpService.Result read(GatewayUniqueIpConfig cfg, GatewayUniqueIpStore storage, String gateway) {
		return GatewayUniqueIpService.summarize(cfg, MARCH, gateway, storage.forPeriod(MARCH, gateway), READY, NOW);
	}

	private static Report report(String node, String gateway, Entry entry) {
		return new Report(node, gateway, false, true, List.of(entry));
	}

	private static Entry entry(Period period, String zone, String key, int index) {
		byte[] registers = new byte[1 << 12];
		registers[index] = 1;
		return new Entry(period, new Profile(1, zone, 12, period.month(), key), period.fromMs(), period.toMs(), false, registers);
	}

	private static GatewayUniqueIpConfig config(Path directory, int budget) {
		return new GatewayUniqueIpConfig(true, true, "UTC", 12, 4, 2, 32 * 1024, budget, 1000, null, null, directory.toString());
	}
}
