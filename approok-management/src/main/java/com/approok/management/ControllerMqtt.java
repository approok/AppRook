package com.approok.management;

import static com.approok.management.ManagementUserRepository.ADMIN_AUTHORITY;

import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

import com.approok.core.eventbus.EventBus;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.type.NodeType;
import com.approok.web.AbstractController;
import com.approok.web.HttpMethod;
import com.approok.web.HttpUtil;
import com.approok.web.Service;
import com.approok.web.ServiceMethod;
import com.approok.web.http.HttpRoutingContext;

import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpResponseStatus;

/** Read-only MQTT broker observations from the current cluster membership. */
@Service(rootPath = "mqtt", version = "1.0.0")
public final class ControllerMqtt extends AbstractController {
	private static final int MAX_BROKERS = 16;
	private static final int MAX_REPORT_BYTES = 24 * 1024;
	private final AtomicBoolean collecting = new AtomicBoolean();
	private final int refreshIntervalMs;

	ControllerMqtt(int refreshIntervalMs) { this.refreshIntervalMs = refreshIntervalMs; }

	/** Reads bounded broker snapshots without waiting on a Management event loop. */
	@ServiceMethod(method = HttpMethod.GET, path = "brokers", authorities = ADMIN_AUTHORITY)
	public void brokers(HttpRoutingContext context) {
		context.response().headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store");
		if (!collecting.compareAndSet(false, true)) {
			unavailable(context);
			return;
		}
		var inspection = new ClusterInspection(application());
		long queriedAt = System.currentTimeMillis();
		try {
			inspection.onWorker(() -> inspection.members().stream().filter(node -> node.nodeType() == NodeType.MqttBrokerApp)
					.limit(MAX_BROKERS + 1L).toList())
				.thenCompose(nodes -> inspection.snapshotBatches(nodes.stream().limit(MAX_BROKERS).toList(),
					node -> inspection.snapshot(node, EventBus.mqttBrokerInspectionTopic(node.id()), new JsonObject(), queriedAt,
						MAX_REPORT_BYTES, body -> validate(node.id(), Json.decodeValue(body, Report.class)), Report::observedAt)
						.thenApply(result -> new Broker(node.id(), node.name(), result.reason(), result.sample())))
					.thenApply(brokers -> new Snapshot(queriedAt, refreshIntervalMs, nodes.size() > MAX_BROKERS, brokers)))
				.whenComplete((snapshot, failure) -> {
					collecting.set(false);
					if (failure == null) HttpUtil.endResponse(context.response(), HttpResponseStatus.OK, Json.encode(snapshot));
					else unavailable(context);
				});
		} catch (RejectedExecutionException rejected) {
			collecting.set(false);
			unavailable(context);
		}
	}

	private static void unavailable(HttpRoutingContext context) {
		HttpUtil.endResponse(context.response(), HttpResponseStatus.SERVICE_UNAVAILABLE,
			new JsonObject().put("error", "mqtt_observation_unavailable"));
	}

	private static Report validate(String nodeId, Report report) {
		if (report == null || report.version() != 1 || !nodeId.equals(report.nodeId())
				|| report.listeners() == null || report.listeners().size() > 16
				|| report.sessions() == null || report.sessions().size() > 12 || report.sessionCount() < report.sessions().size()
				|| report.listeners().stream().anyMatch(listener -> listener == null || listener.host() == null
					|| listener.port() < 1 || listener.port() > 65535)
				|| report.sessions().stream().anyMatch(session -> session == null || session.clientId() == null
					|| session.clientId().length() > 121 || session.pending() < 0)) {
			throw new IllegalArgumentException("Invalid MQTT broker report");
		}
		return report;
	}

	private record Snapshot(long queriedAt, int refreshIntervalMs, boolean truncated, List<Broker> brokers) {}
	private record Broker(String nodeId, String name, String issue, Report sample) {}
	private record Listener(String host, int port, boolean tls) {}
	private record Session(String clientId, boolean connected, boolean persistent, int pending) {}
	private record Report(int version, String nodeId, long observedAt, boolean accepting, String store, int connected, int offline,
			long pending, long inflightBytes, long maxInflightBytes, long rejectedPackets, long droppedQos0,
			long receivedQos0, long receivedQos1, long writtenQos0, long writtenQos1, List<Listener> listeners,
			int listenerCount, List<Session> sessions, int sessionCount) {}
}
