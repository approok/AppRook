package com.approok.examples.management;

import static org.junit.jupiter.api.Assertions.*;

import java.net.Socket;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.json.JsonObject;
import com.approok.core.log.Logger;
import com.approok.examples.management.ManagementDemoTelemetryHealthIT.Api;
import com.approok.examples.management.ManagementDemoTelemetryHealthIT.Cluster;

class ManagementDemoTcpListenerHistoryIT {
	@Test void measuresLiveReadWriteAndConnectionsAndFollowsTheSameEndpointAfterRestart(@TempDir Path directory) throws Exception {
		var config = new JsonObject().put("schemaVersion", 1).put("resourceHistory", new JsonObject().put("enabled", true)
				.put("directory", directory.resolve("history").toString()).put("maxDiskBytes", 8L << 20)
				.put("tcpListenerDetails", new JsonObject().put("enabled", true).put("maxDiskBytes", 4L << 20)));
		var runtime = AppRookConfig.defaultConfig();
		runtime.setWorkerThreadCount(1);
		runtime.setContextThreadCount(1);
		var client = new EventBusApplication("tcp-history-client", runtime);
		client.logger(Logger.create());
		try (var cluster = new Cluster(directory, Map.of(), config, Map.of(), List.of("discovery", "catalog", "shipping", "management"));
				var api = cluster.setup(cluster.firstRun)) {
			assertEquals(401, api.fetch("nodes/workload-history", false).statusCode());
			assertTrue(fetch(api, "nodes/workload-history").getBoolean("tcpListenerMetricsEnabled"));
			var catalog = listener(api, "catalog", row -> true);
			var shipping = listener(api, "shipping", row -> true);
			long from = floor(System.currentTimeMillis());
			Thread.sleep(6_500);
			long to;
			try (var idle = new Socket(DemoNode.HOST, DemoNode.Role.SHIPPING.tcpPort(cluster.base))) {
				for (int i = 0; i < 6; i++) {
					DemoTcp.exchange(client, DemoNode.Role.CATALOG, cluster.base);
					Thread.sleep(400);
				}
				Thread.sleep(5_500);
				to = floor(System.currentTimeMillis()) + 15_000;
				var catalogHistory = await(() -> {
					var points = points(query(api, catalog, from, to, false));
					return sum(points, "openedConnections") >= 6 && sum(points, "closedConnections") >= 6 ? points : null;
				});
				assertTrue(sum(catalogHistory, "readKiBPerSecond") > 0);
				assertTrue(sum(catalogHistory, "writeKiBPerSecond") > 0);
				assertTrue(catalogHistory.stream().anyMatch(point -> point.getJsonObject("resource").getDouble("value", 0) > 0));
				assertTrue(catalogHistory.stream().anyMatch(point -> point.getJsonObject("rates").getJsonObject("TCP").getDouble("value", 0) > 0));
				var shippingHistory = await(() -> {
					var points = points(query(api, shipping, from, to, false));
					return sum(points, "activeConnections") > 0 ? points : null;
				});
				assertEquals(0.0, sum(shippingHistory, "readKiBPerSecond"));
				assertTrue(shippingHistory.stream().anyMatch(point -> Double.valueOf(0).equals(metric(point, "readKiBPerSecond"))));
				assertEquals(0.0, sum(shippingHistory, "writeKiBPerSecond"));
			}

			cluster.stop("catalog");
			cluster.start("catalog", cluster.firstRun, config);
			var rebound = listener(api, "catalog", row -> !catalog.getString("id").equals(row.getString("id")));
			assertEquals(catalog.getString("historyKey"), rebound.getString("historyKey"));
			assertEquals(0.0, sum(points(query(api, rebound, from, to, false)), "readKiBPerSecond"));
			var retained = await(() -> {
				var points = points(query(api, rebound, from, to, true));
				return sum(points, "readKiBPerSecond") > 0 ? points : null;
			});
			assertTrue(sum(retained, "openedConnections") >= 6);
			assertTrue(retained.stream().anyMatch(point -> point.getBoolean("previousInstance", false)));
			System.out.printf("TCP listener history HTTPS %d, Catalog opens %.0f, closes %.0f, Shipping observed idle with active connections%n",
					cluster.base + 5, sum(retained, "openedConnections"), sum(retained, "closedConnections"));
		} finally {
			client.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
			client.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
		}
	}

	private static JsonObject listener(Api api, String name, Predicate<JsonObject> condition) throws Exception {
		return await(() -> fetch(api, "tcp-servers/list").getJsonArray("servers").streamAsJsonObject().filter(row ->
				name.equals(row.getString("nodeName")) && "application".equals(row.getString("kind"))
						&& "listening".equals(row.getString("state")) && condition.test(row)).findFirst().orElse(null));
	}

	private static JsonObject query(Api api, JsonObject listener, long from, long to, boolean stable) throws Exception {
		var result = fetch(api, "nodes/workload-history?kind=TCP&nodeId=" + listener.getString("nodeId")
				+ "&key=" + URLEncoder.encode(listener.getString("id"), StandardCharsets.UTF_8)
				+ (stable ? "&historyKey=" + listener.getString("historyKey") : "")
				+ "&fromMs=" + from + "&toMs=" + to + "&resolutionSeconds=15");
		assertTrue(result.containsKey("tcpCollectionState"));
		return result;
	}

	private static double sum(List<JsonObject> points, String name) {
		return points.stream().map(point -> metric(point, name)).filter(java.util.Objects::nonNull).mapToDouble(Double::doubleValue).sum();
	}

	private static Double metric(JsonObject point, String name) {
		var tcp = point.getJsonObject("tcp");
		return tcp == null ? null : tcp.getJsonObject(name).getDouble("value");
	}

	private static List<JsonObject> points(JsonObject result) { return result.getJsonArray("buckets").streamAsJsonObject().toList(); }
	private static long floor(long time) { return Math.floorDiv(time, 15_000) * 15_000; }

	private static JsonObject fetch(Api api, String path) throws Exception {
		var response = api.fetch(path, true);
		assertEquals(200, response.statusCode(), response.body());
		return new JsonObject(response.body());
	}

	private static <T> T await(Checked<T> condition) throws Exception {
		long deadline = System.nanoTime() + Duration.ofSeconds(45).toNanos();
		do {
			T value = condition.get();
			if (value != null) return value;
			Thread.sleep(200);
		} while (System.nanoTime() < deadline);
		throw new AssertionError("Timed out waiting for isolated TCP listener history");
	}

	@FunctionalInterface private interface Checked<T> { T get() throws Exception; }
}
