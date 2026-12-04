package com.approok.examples.management;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.core.json.JsonObject;
import com.approok.examples.management.ManagementDemoTelemetryHealthIT.Api;
import com.approok.examples.management.ManagementDemoTelemetryHealthIT.Cluster;

class ManagementDemoPerformanceIT {
	private static final List<String> ROLES = List.of("discovery", "eventbus", "auth", "orders", "inventory", "gateway", "management");
	private static final int FINE = 5;
	private static final int COARSE = 15;

	@Test void measuresRealGatewayHttpAndRemoteConsumerWork(@TempDir Path directory) throws Exception {
		var config = profile(directory, true, true);
		try (var cluster = new Cluster(directory, Map.of("APPROOK_DEMO_PERFORMANCE_EXERCISE", "true"), config,
				Map.of("inventory", profile(directory, false, true)), ROLES);
			 var probe = new DemoProbe(cluster.base, cluster.firstRun)) {
			String orders;
			String worker;
			long from;
			long to;
			List<Map<String, Object>> preserved;
			String ordersListener;
			String ordersHistoryKey;
			try (var api = cluster.setup(cluster.firstRun); var client = HttpClient.newHttpClient()) {
				assertEquals(401, api.fetch("traffic/performance", false).statusCode());
				assertEquals(401, api.fetch("traffic/resource-performance", false).statusCode());
				var detailSettings = fetch(api, "traffic/resource-performance").getJsonObject("settings");
				assertTrue(detailSettings.getBoolean("httpEnabled") && detailSettings.getBoolean("eventBusEnabled"));
				var policy = await(() -> {
					var result = fetch(api, "traffic/performance");
					return result.getJsonArray("nodes").size() == 7 ? result : null;
				});
				orders = node(policy, "orders");
				worker = node(policy, "eventbus");
				String gateway = node(policy, "gateway");
				String inventory = node(policy, "inventory");
				String auth = node(policy, "auth");
				var ordersHttp = listener(api, orders);
				ordersListener = ordersHttp.getString("listenerId");
				ordersHistoryKey = ordersHttp.getString("historyKey");
				var gatewayHttp = listener(api, gateway);
				assertFalse(policy.encode().contains("directory"));
				assertEquals(400, api.fetch("traffic/performance?protocol=TCP", true).statusCode());
				long quiet = floor(System.currentTimeMillis(), FINE);
				await(() -> "disabled".equals(query(api, quiet, quiet + 5000, FINE, "HTTP", inventory).getString("sourceState")) ? true : null);
				var empty = await(() -> {
					var point = buckets(query(api, quiet, quiet + 5000, FINE, "HTTP", auth)).getFirst();
					return "complete".equals(point.getString("coverage")) ? point : null;
				});
				assertEquals(0, empty.getLong("observations").longValue());
				assertNull(empty.getDouble("errorRatePercent"));
				assertNull(empty.getInteger("p95Ms"));
				var quietTopic = await(() -> {
					var point = buckets(topic(api, quiet, quiet + 5000, FINE, worker, DemoNode.EVENT_TOPIC)).getFirst();
					return "complete".equals(point.getString("coverage")) ? point : null;
				});
				assertEquals(0, quietTopic.getLong("observations").longValue());
				assertNull(quietTopic.getDouble("errorRatePercent"));
				assertNull(quietTopic.getInteger("p95Ms"));

				from = floor(System.currentTimeMillis(), COARSE);
				for (int i = 0; i < 12; i++) probe.verifyPerformanceSample(i % 3 == 0, i >= 6);
				var inputError = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + (cluster.base + 1)
						+ "/api/orders/performance-client-error")).timeout(Duration.ofSeconds(4)).GET().build();
				assertEquals(400, client.send(inputError, HttpResponse.BodyHandlers.discarding()).statusCode());
				to = floor(System.currentTimeMillis(), COARSE) + COARSE * 1000L;

				var orderFine = await(() -> {
					var points = buckets(query(api, from, to, FINE, "HTTP", orders));
					return sum(points, "observations") == 13 ? points : null;
				});
				var eventFine = await(() -> {
					var points = buckets(query(api, from, to, FINE, "EVENTBUS", worker));
					return sum(points, "errors") == 4 ? points : null;
				});
				assertEquals(4, sum(orderFine, "errors"));
				assertEquals(13, sum(orderFine, "latencySamples"));
				assertTrue(sum(eventFine, "observations") >= 12);
				assertTrue(eventFine.stream().anyMatch(point -> point.getInteger("p95Ms", 0) >= 64));
				assertTrue(orderFine.stream().anyMatch(point -> point.getInteger("p95Ms", 0) >= 64
						&& point.getLong("lastObservedAt", 0) >= from));
				assertTrue(orderFine.stream().anyMatch(point -> point.getDouble("errorRatePercent", 0) > 0));

				var orderCoarse = buckets(query(api, from, to, COARSE, "HTTP", orders));
				assertArrayEquals(histogram(orderFine), histogram(orderCoarse));
				var gatewayFine = await(() -> {
					var points = buckets(query(api, from, to, FINE, "HTTP", gateway));
					return sum(points, "observations") == 13 ? points : null;
				});
				var all = buckets(query(api, from, to, FINE, "HTTP", ""));
				var combined = histogram(orderFine);
				var front = histogram(gatewayFine);
				for (int i = 0; i < combined.length; i++) combined[i] += front[i];
				assertArrayEquals(combined, histogram(all));
				var detailOrders = await(() -> {
					var points = buckets(http(api, from, to, FINE, orders, ordersListener, ordersHistoryKey));
					return sum(points, "observations") == 13 ? points : null;
				});
				var detailGateway = await(() -> {
					var points = buckets(http(api, from, to, FINE, gateway, gatewayHttp.getString("listenerId"), null));
					return sum(points, "observations") == 13 ? points : null;
				});
				assertArrayEquals(histogram(orderFine), histogram(detailOrders));
				assertArrayEquals(histogram(gatewayFine), histogram(detailGateway));
				assertEquals(4, sum(detailOrders, "errors"));
				assertEquals(0, sum(detailOrders, "aborted"));
				assertTrue(buckets(http(api, from, to, FINE, gateway, ordersListener, null)).stream()
						.allMatch(point -> "missing".equals(point.getString("coverage"))));
				var detailCoarse = buckets(http(api, from, to, COARSE, orders, ordersListener, ordersHistoryKey));
				assertArrayEquals(histogram(detailOrders), histogram(detailCoarse));
				detailCoarse.forEach(ManagementDemoPerformanceIT::assertPercentile);

				var firstTopic = await(() -> topicWithSixResults(api, from, to, worker, DemoNode.EVENT_TOPIC));
				var secondTopic = await(() -> topicWithSixResults(api, from, to, worker, DemoNode.SECONDARY_PERFORMANCE_TOPIC));
				assertEquals(2, sum(firstTopic, "errors"));
				assertEquals(2, sum(secondTopic, "errors"));
				assertTrue(p95(firstTopic) > p95(secondTopic), "The two topics must retain independent latency distributions");
				for (String eventTopic : List.of(DemoNode.EVENT_TOPIC, DemoNode.SECONDARY_PERFORMANCE_TOPIC)) {
					var fine = buckets(topic(api, from, to, FINE, worker, eventTopic));
					var coarse = buckets(topic(api, from, to, COARSE, worker, eventTopic));
					assertArrayEquals(histogram(fine), histogram(coarse));
					coarse.forEach(ManagementDemoPerformanceIT::assertPercentile);
				}
				var health = api.health().getJsonObject("configuration").getJsonObject("performance");
				assertTrue(health.getBoolean("httpEnabled") && health.getBoolean("eventBusEnabled"));
				assertEquals(32, health.getInteger("maxPendingBuckets").intValue());
				preserved = orderCoarse.stream().map(JsonObject::toMap).toList();
				System.out.printf("Performance HTTPS %d Orders HTTP %d/%d errors, max bucket p95 %d ms; EventBus %d/%d errors, max bucket p95 %d ms%n",
						cluster.base + 5, sum(orderFine, "errors"), sum(orderFine, "observations"), p95(orderFine),
						sum(eventFine, "errors"), sum(eventFine, "observations"), p95(eventFine));
			}
			long restarting = System.currentTimeMillis();
			try (var api = cluster.open(cluster.restartManagement(config))) {
				var reopened = buckets(query(api, from, to, COARSE, "HTTP", orders));
				var savedHistogram = preserved.stream().map(row -> new JsonObject(row)).toList();
				assertArrayEquals(histogram(savedHistogram), histogram(reopened));
				assertEquals(sum(savedHistogram, "errors"), sum(reopened, "errors"));
				var reopenedListener = buckets(http(api, from, to, COARSE, orders, ordersListener, ordersHistoryKey));
				assertArrayEquals(histogram(savedHistogram), histogram(reopenedListener));
				probe.verifyPerformanceSample(true);
				await(() -> {
					long now = System.currentTimeMillis();
					var points = buckets(query(api, floor(restarting, FINE), floor(now, FINE) + 5000, FINE, "EVENTBUS", worker));
					return points.stream().anyMatch(point -> point.getLong("lastObservedAt", 0) > restarting
							&& point.getLong("errors", 0) >= 1) ? true : null;
				});
			}
		}
	}

	private static void assertPercentile(JsonObject point) {
		long samples = point.getLong("latencySamples");
		if (samples == 0) {
			assertNull(point.getInteger("p95Ms"));
			return;
		}
		long rank = (long) Math.ceil(0.95 * samples);
		var histogram = point.getJsonArray("latencyHistogram");
		var bounds = com.approok.core.traffic.PerformanceTrendCounters.UPPER_BOUNDS_MS;
		int index = 0;
		while (rank > ((Number) histogram.get(index)).longValue()) rank -= ((Number) histogram.get(index++)).longValue();
		assertEquals(bounds.get(Math.min(index, bounds.size() - 1)), point.getInteger("p95Ms"));
		assertEquals(index == bounds.size(), point.getBoolean("p95Overflow"));
	}

	private static JsonObject listener(Api api, String node) throws Exception {
		return await(() -> fetch(api, "http-servers/list").getJsonArray("servers").streamAsJsonObject()
				.filter(server -> node.equals(server.getString("nodeId")) && "listening".equals(server.getString("state"))
						&& !"cluster_discovery".equals(server.getString("kind"))).findFirst().orElse(null));
	}

	private static List<JsonObject> topicWithSixResults(Api api, long from, long to, String worker, String topic) throws Exception {
		var points = buckets(topic(api, from, to, FINE, worker, topic));
		return sum(points, "observations") == 6 ? points : null;
	}

	private static JsonObject topic(Api api, long from, long to, int resolution, String node, String topic) throws Exception {
		return fetch(api, resourceQuery(from, to, resolution, node) + "&protocol=EVENTBUS&topic="
				+ URLEncoder.encode(topic, StandardCharsets.UTF_8));
	}

	private static JsonObject http(Api api, long from, long to, int resolution, String node, String listener, String historyKey) throws Exception {
		return fetch(api, resourceQuery(from, to, resolution, node) + "&protocol=HTTP&listenerId=" + listener
				+ (historyKey == null ? "" : "&historyKey=" + historyKey));
	}

	private static String resourceQuery(long from, long to, int resolution, String node) {
		return "traffic/resource-performance?fromMs=" + from + "&toMs=" + to + "&resolutionSeconds=" + resolution + "&sourceNodeId=" + node;
	}

	private static int p95(List<JsonObject> points) { return points.stream().mapToInt(point -> point.getInteger("p95Ms", 0)).max().orElseThrow(); }
	private static long floor(long now, int width) { return Math.floorDiv(now, width * 1000L) * width * 1000L; }
	private static long sum(List<JsonObject> points, String field) { return points.stream().mapToLong(point -> point.getLong(field, 0)).sum(); }
	private static List<JsonObject> buckets(JsonObject value) { return value.getJsonArray("buckets").streamAsJsonObject().toList(); }

	private static long[] histogram(List<JsonObject> points) {
		var bins = new long[com.approok.core.traffic.PerformanceTrendCounters.BIN_COUNT];
		for (var point : points) {
			var counts = point.getJsonArray("latencyHistogram");
			for (int i = 0; i < bins.length; i++) bins[i] += ((Number) counts.get(i)).longValue();
		}
		return bins;
	}

	private static String node(JsonObject policy, String name) {
		return policy.getJsonArray("nodes").streamAsJsonObject().filter(node -> name.equals(node.getString("name")))
				.findFirst().orElseThrow().getString("nodeId");
	}

	private static JsonObject query(Api api, long from, long to, int width, String protocol, String source) throws Exception {
		return fetch(api, "traffic/performance?fromMs=" + from + "&toMs=" + to + "&resolutionSeconds=" + width + "&protocol=" + protocol
				+ (source.isEmpty() ? "" : "&sourceNodeId=" + source));
	}

	private static JsonObject fetch(Api api, String path) throws Exception {
		var response = api.fetch(path, true);
		assertEquals(200, response.statusCode(), response.body());
		assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
		return new JsonObject(response.body());
	}

	private static JsonObject profile(Path directory, boolean http, boolean eventBus) {
		var storage = new JsonObject().put("enabled", true).put("directory", directory.resolve("performance-private").toString())
				.put("pollIntervalMs", 700).put("allowedLatenessSeconds", 60).put("maxDiskBytes", 8L * 1024 * 1024)
				.put("tiers", new com.approok.core.json.JsonArray("""
						[{"resolutionSeconds":5,"retentionSeconds":30,"maxBytes":2000000},
						 {"resolutionSeconds":15,"retentionSeconds":90,"maxBytes":2000000},
						 {"resolutionSeconds":60,"retentionSeconds":300,"maxBytes":2000000}]
						"""));
		return new JsonObject().put("schemaVersion", 1).put("performance",
				new JsonObject().put("httpEnabled", http).put("eventBusEnabled", eventBus).put("storage", storage)
						.put("resources", new JsonObject().put("httpEnabled", http).put("eventBusEnabled", eventBus)));
	}

	private static <T> T await(Checked<T> condition) throws Exception {
		long deadline = System.nanoTime() + Duration.ofSeconds(45).toNanos();
		do {
			T value = condition.get();
			if (value != null) return value;
			Thread.sleep(200);
		} while (System.nanoTime() < deadline);
		throw new AssertionError("Timed out waiting for isolated performance history");
	}

	@FunctionalInterface private interface Checked<T> { T get() throws Exception; }
}
