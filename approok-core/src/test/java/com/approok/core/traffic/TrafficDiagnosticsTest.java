package com.approok.core.traffic;

import static com.approok.core.traffic.TrafficDiagnostics.Protocol.EVENTBUS;
import static com.approok.core.traffic.TrafficDiagnostics.Protocol.TCP;
import static org.junit.jupiter.api.Assertions.*;

import java.net.InetAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import com.approok.core.json.Json;
import com.approok.core.json.JsonDecodeException;
import com.approok.core.json.JsonObject;
import com.approok.core.telemetry.TelemetryConfig;
import com.approok.core.telemetry.TelemetryConfig.LiveTraffic;

import io.netty.util.NetUtil;
import org.junit.jupiter.api.Test;

class TrafficDiagnosticsTest {
	@Test
	void rollsDirectionalTotalsForwardAndReportsDroppedSeries() {
		var now = new AtomicLong(Duration.ofSeconds(100).toNanos());
		var traffic = new TrafficDiagnostics(now::get, new LiveTraffic(300, 5, 2, 2, null));
		traffic.record("a", "b", TCP, 40);
		traffic.record("a", "a", TCP, 100);
		now.addAndGet(Duration.ofSeconds(5).toNanos());
		traffic.record("a", "b", TCP, 60);
		traffic.record("b", "a", EVENTBUS, 3);
		traffic.record("a", "c", TCP, 100);
		var current = traffic.sample("a");
		assertTrue(current.linksTruncated());
		assertTrue(current.links().contains(new TrafficDiagnostics.Link("a", "b", TCP, 100)));
		assertTrue(current.links().contains(new TrafficDiagnostics.Link("b", "a", EVENTBUS, 3)));
		assertEquals(2, current.links().size());

		now.addAndGet(Duration.ofSeconds(295).toNanos());
		var rolled = traffic.sample("a");
		assertTrue(rolled.links().contains(new TrafficDiagnostics.Link("a", "b", TCP, 60)));
		assertTrue(rolled.linksTruncated());
		now.addAndGet(Duration.ofSeconds(5).toNanos());
		assertTrue(traffic.sample("a").links().isEmpty());
		assertFalse(traffic.sample("a").linksTruncated());
	}

	@Test
	void fullEdgeMapAdmitsNewSeriesAsSoonAsAnExpiredSlotIsAvailable() {
		var now = new AtomicLong();
		var traffic = new TrafficDiagnostics(now::get, new LiveTraffic(12, 3, 1, 2, null));
		traffic.record("a", "expires", TCP, 10);
		traffic.record("a", "retained", TCP, 20);
		now.set(Duration.ofSeconds(3).toNanos());
		traffic.record("a", "retained", TCP, 30);
		for (int i = 0; i < 100; i++) traffic.record("a", "new", TCP, 1);
		now.set(Duration.ofSeconds(12).toNanos());
		traffic.record("a", "new", TCP, 40);
		var report = traffic.sample("a");
		assertEquals(2, report.links().size());
		assertTrue(report.linksTruncated());
		assertTrue(report.links().contains(new TrafficDiagnostics.Link("a", "retained", TCP, 30)));
		assertTrue(report.links().contains(new TrafficDiagnostics.Link("a", "new", TCP, 40)));
	}

	@Test
	void concurrentReadersAndWritersKeepExactEdgeAndGatewayTotals() throws Exception {
		var traffic = new TrafficDiagnostics(() -> 0, new LiveTraffic(300, 5, 8, 8, null));
		var ingress = traffic.enableGateway(peer -> "TR", false);
		var commonAddress = NetUtil.createInetAddressFromIpAddressString("127.0.0.1");
		var otherAddress = NetUtil.createInetAddressFromIpAddressString("192.0.2.10");
		int workers = 4;
		int iterations = 2_000;
		try (var executor = Executors.newFixedThreadPool(workers + 1)) {
			var tasks = new ArrayList<Future<?>>();
			for (int i = 0; i < workers; i++) {
				String peerId = "node-" + i;
				tasks.add(executor.submit(() -> {
					var common = ingress.observePeer(commonAddress);
					var other = ingress.observePeer(otherAddress);
					for (int j = 0; j < iterations; j++) {
						traffic.record("a", "shared", TCP, 11);
						traffic.record("a", peerId, EVENTBUS, 1);
						common.record();
						other.record();
					}
				}));
			}
			tasks.add(executor.submit(() -> {
				for (int i = 0; i < iterations; i++) traffic.sample("a");
			}));
			for (var task : tasks) task.get(10, TimeUnit.SECONDS);
		}
		var report = traffic.sample("a");
		assertFalse(report.linksTruncated());
		assertEquals(workers + 1, report.links().size());
		assertTrue(report.links().contains(new TrafficDiagnostics.Link("a", "shared", TCP, 11L * workers * iterations)));
		for (int i = 0; i < workers; i++) {
			assertTrue(report.links().contains(new TrafficDiagnostics.Link("a", "node-" + i, EVENTBUS, iterations)));
		}
		var gateway = report.gatewayIngress();
		assertFalse(gateway.truncated());
		assertTrue(gateway.groups().contains(new TrafficDiagnostics.CountryGroup("PRIVATE", 1, workers * iterations)));
		assertTrue(gateway.groups().contains(new TrafficDiagnostics.CountryGroup("TR", 1, workers * iterations)));
	}

	@Test
	void gatewayCountsEveryRequestWhileBoundingAndExpiringUniqueAddresses() throws Exception {
		var now = new AtomicLong(0);
		var traffic = new TrafficDiagnostics(now::get, new LiveTraffic(300, 5, 2, 2, null));
		var ingress = traffic.enableGateway(peer -> "TR", false);
		var loopback = InetAddress.getByAddress(new byte[]{127, 0, 0, 1});
		ingress.record(loopback);
		ingress.record(loopback);
		ingress.record(InetAddress.getByAddress(new byte[]{8, 8, 8, 8}));
		assertTrue(traffic.sample("gateway").gatewayIngress().groups()
				.contains(new TrafficDiagnostics.CountryGroup("PRIVATE", 1, 2)));

		now.addAndGet(Duration.ofSeconds(5).toNanos());
		ingress.record(InetAddress.getByAddress(new byte[]{1, 1, 1, 1}));
		ingress.record(null);
		var report = traffic.sample("gateway").gatewayIngress();
		assertTrue(report.truncated());
		assertTrue(report.addressUnavailable());
		assertTrue(report.groups().contains(new TrafficDiagnostics.CountryGroup("PRIVATE", 0, 2)));
		assertTrue(report.groups().contains(new TrafficDiagnostics.CountryGroup("TR", 2, 2)));
		assertTrue(report.groups().contains(new TrafficDiagnostics.CountryGroup("UNKNOWN", 0, 1)));

		now.addAndGet(Duration.ofSeconds(295).toNanos());
		report = traffic.sample("gateway").gatewayIngress();
		assertFalse(report.truncated());
		assertTrue(report.groups().contains(new TrafficDiagnostics.CountryGroup("TR", 1, 1)));
		assertEquals(2, report.groups().size());
	}

	@Test
	void configuredBucketSpacingAndLimitsAreUsedByBothMeters() throws Exception {
		var live = TelemetryConfig.of(new JsonObject("""
				{"schemaVersion":1,"liveTraffic":{"windowSeconds":12,"bucketSeconds":3,"maxAddresses":1,"maxEdges":1}}
				""")).liveTraffic();
		var now = new AtomicLong();
		var traffic = new TrafficDiagnostics(now::get, live);
		var ingress = traffic.enableGateway(peer -> null, TrafficDiagnostics.CountryData.NOT_CONFIGURED);
		traffic.record("a", "b", TCP, 12);
		ingress.record(NetUtil.createInetAddressFromIpAddressString("127.0.0.1"));
		now.addAndGet(Duration.ofSeconds(3).toNanos());
		traffic.record("a", "c", TCP, 15);
		ingress.record(NetUtil.createInetAddressFromIpAddressString("192.0.2.10"));
		var before = traffic.sample("a");
		assertEquals(12, before.windowSeconds());
		assertEquals(3, before.bucketSeconds());
		assertTrue(before.linksTruncated());
		assertTrue(before.gatewayIngress().truncated());
		assertTrue(before.gatewayIngress().groups().contains(new TrafficDiagnostics.CountryGroup("PRIVATE", 0, 1)));
		assertTrue(before.gatewayIngress().groups().contains(new TrafficDiagnostics.CountryGroup("UNKNOWN", 1, 1)));
		now.addAndGet(Duration.ofSeconds(9).toNanos());
		var after = traffic.sample("a");
		assertTrue(after.links().isEmpty());
		assertFalse(after.gatewayIngress().truncated());
		assertEquals(1, after.gatewayIngress().groups().size());
	}

	@Test
	void defaultsLegacyReportWindowsAndRejectsInvalidConfigurationOrOversizeReports() {
		var legacy = Json.decodeValue("""
				{"nodeId":"old","links":[],"linksTruncated":false}
				""", TrafficDiagnostics.Sample.class);
		assertEquals(300, legacy.windowSeconds());
		assertEquals(5, legacy.bucketSeconds());
		assertThrows(JsonDecodeException.class, () -> TelemetryConfig.of(new JsonObject("""
				{"schemaVersion":1,"liveTraffic":{"windowSeconds":11,"bucketSeconds":3}}
				""")));
		assertThrows(JsonDecodeException.class, () -> TelemetryConfig.of(new JsonObject("""
				{"schemaVersion":1,"liveTraffic":{"maxAddresses":0}}
				""")));
		var traffic = new TrafficDiagnostics();
		traffic.record("a", "x".repeat(TrafficDiagnostics.MAX_REPORT_BYTES), TCP, 1);
		assertNull(traffic.encodeReport("a"));
	}
}
