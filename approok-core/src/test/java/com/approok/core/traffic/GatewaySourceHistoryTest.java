package com.approok.core.traffic;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;

import com.approok.core.json.Json;
import com.approok.core.json.JsonDecodeException;
import com.approok.core.json.JsonObject;
import com.approok.core.telemetry.TelemetryConfig;
import com.approok.core.traffic.GatewaySourceHistory.Grain;
import com.approok.core.traffic.GatewaySourceHistory.Period;

import io.netty.util.NetUtil;

class GatewaySourceHistoryTest {
	@Test
	void mergesTheSamePeerAcrossDaysAndGatewaysInOneKeyEpoch() throws Exception {
		byte[] key = new byte[32];
		var config = config("{\"dailyEnabled\":true,\"monthlyEnabled\":true}").gatewayUniqueIp();
		var first = new GatewaySourceHistory(config, Clock.fixed(Instant.parse("2026-03-01T12:00:00Z"), ZoneOffset.UTC), "test", "gateway-a", key);
		var second = new GatewaySourceHistory(config, Clock.fixed(Instant.parse("2026-03-02T12:00:00Z"), ZoneOffset.UTC), "test", "gateway-b", key);
		var peer = InetAddress.getByName("192.0.2.90");
		first.record(peer);
		second.record(peer);
		var a = first.report("one");
		var b = second.report("two");
		assertEquals("2026-03-01", a.entries().getFirst().period().id());
		assertEquals("2026-03-02", b.entries().getFirst().period().id());
		assertEquals(a.entries().getFirst().profile(), b.entries().getFirst().profile());
		assertEquals(a.entries().getLast().profile(), b.entries().getLast().profile());
		assertArrayEquals(a.entries().getLast().registers(), b.entries().getLast().registers());
		byte[] union = a.entries().getLast().registers().clone();
		DenseHyperLogLog.merge(union, b.entries().getLast().registers());
		assertEquals(1, DenseHyperLogLog.estimate(union));
		second.record(InetAddress.getByName("192.0.2.91"));
		DenseHyperLogLog.merge(union, second.report("two").entries().getLast().registers());
		assertEquals(2, DenseHyperLogLog.estimate(union));
		assertFalse(Json.encode(b).contains(peer.getHostAddress()));
		assertTrue(a.entries().stream().allMatch(entry -> DenseHyperLogLog.valid(entry.registers(), config.precision())));
	}

	@Test
	void dailyOnlyProfileAndLegacyDefaults() {
		assertNull(TelemetryConfig.of(new JsonObject("{\"schemaVersion\":1}")).gatewayUniqueIp());
		assertFalse(config("{}").gatewayUniqueIp().enabled());
		var settings = config("{\"dailyEnabled\":true}").gatewayUniqueIp();
		assertEquals("UTC", settings.timeZone());
		assertTrue(settings.dailyEnabled());
		assertFalse(settings.monthlyEnabled());
		var history = new GatewaySourceHistory(settings, Clock.fixed(Instant.parse("2026-03-01T12:00:00Z"), ZoneOffset.UTC), "test", "a", new byte[32]);
		history.start();
		var entries = history.report("one").entries();
		assertEquals(1, entries.size());
		assertEquals(Grain.DAILY, entries.getFirst().period().grain());
		assertEquals(0, DenseHyperLogLog.estimate(entries.getFirst().registers()));
		assertThrows(JsonDecodeException.class, () -> config("{\"dailyEnabled\":\"true\"}"));
		assertThrows(JsonDecodeException.class, () -> config("{\"timeZone\":\"no-such-zone\"}"));
		assertThrows(JsonDecodeException.class, () -> config("{\"dailyEnabled\":true,\"precision\":16,\"maxGatewayBytes\":256}"));
	}

	@Test
	void monthlyOnlyProfileAndCalendarKeyBoundaries() {
		var settings = config("{\"monthlyEnabled\":true,\"timeZone\":\"Europe/Berlin\"}").gatewayUniqueIp();
		assertFalse(settings.dailyEnabled());
		var start = Instant.parse("2026-03-31T21:59:00Z");
		var end = Instant.parse("2026-03-31T22:00:00Z");
		var march = new GatewaySourceHistory(settings, Clock.fixed(start, ZoneOffset.UTC), "test", "a", new byte[32]);
		var april = new GatewaySourceHistory(settings, Clock.fixed(end, ZoneOffset.UTC), "test", "a", new byte[32]);
		march.record(null);
		april.start();
		var a = march.report("one").entries().getFirst();
		var b = april.report("one").entries().getFirst();
		assertEquals(Grain.MONTHLY, a.period().grain());
		assertEquals("2026-03", a.period().id());
		assertEquals("2026-04", b.period().id());
		assertEquals(a.period().toMs(), b.period().fromMs());
		assertNotEquals(a.profile().epochTag(), b.profile().epochTag());
		assertTrue(a.missingPeer());
		assertEquals(0, DenseHyperLogLog.estimate(a.registers()));
		var day = Period.parse(Grain.DAILY, "2026-03-29", ZoneId.of("Europe/Berlin"));
		assertEquals(23 * 3600_000L, day.toMs() - day.fromMs());
	}

	@Test
	void connectionFingerprintIsRecomputedWhenTheCalendarKeyChanges() {
		var settings = config("{\"monthlyEnabled\":true}").gatewayUniqueIp();
		var address = NetUtil.createInetAddressFromIpAddressString("192.0.2.19");
		var reused = new GatewaySourceHistory.Peer(address);
		var march = new GatewaySourceHistory(settings, Clock.fixed(Instant.parse("2026-03-31T23:59:59Z"), ZoneOffset.UTC),
				"test", "a", new byte[32]);
		var aprilClock = Clock.fixed(Instant.parse("2026-04-01T00:00:00Z"), ZoneOffset.UTC);
		var april = new GatewaySourceHistory(settings, aprilClock, "test", "a", new byte[32]);
		var reference = new GatewaySourceHistory(settings, aprilClock, "test", "a", new byte[32]);
		march.recordPeer(reused);
		april.recordPeer(reused);
		april.recordPeer(reused);
		reference.record(address);
		assertArrayEquals(reference.report("a").entries().getFirst().registers(),
				april.report("a").entries().getFirst().registers());
	}

	private static TelemetryConfig config(String section) {
		return TelemetryConfig.of(new JsonObject("{\"schemaVersion\":1,\"gatewayUniqueIp\":" + section + "}"));
	}
}
