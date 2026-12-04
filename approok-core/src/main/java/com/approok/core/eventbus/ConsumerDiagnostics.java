package com.approok.core.eventbus;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import com.approok.core.Context;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.discovery.EventBusRegistryService;
import com.approok.core.json.Json;
import com.approok.core.json.JsonEncodeException;
import com.fasterxml.jackson.annotation.JsonInclude;

/** Exposes consumer registrations and numeric metrics without handlers or message contents. */
public final class ConsumerDiagnostics {
	/** Fixed window used for the delivered-message rate. */
	public static final int WINDOW_SECONDS = ConsumerTraffic.WINDOW_SECONDS;
	/** Maximum wire size of the application-only inspection. */
	public static final int MAINTENANCE_MAX_BYTES = 128 * 1024;
	private static final int MAX_BINDINGS = 256;
	private static final int MAX_ADVERTISEMENTS = 256;
	private static final int MAX_TOPIC_LENGTH = 2048;
	private static final int MAX_ID_LENGTH = 128;
	private static final String BINDING_LIMIT = "consumer_binding_limit";
	private static final String BINDING_FIELD_LIMIT = "consumer_binding_field_limit";
	private static final String REPORT_SIZE_LIMIT = "consumer_report_size_limit";
	private static final Comparator<Binding> BINDING_ORDER = Comparator.comparing(Binding::topic).thenComparing(Binding::consumerId);

	private ConsumerDiagnostics() {}

	/**
	 * Returns the diagnostic topic for one member.
	 *
	 * @param nodeId the node identifier
	 * @return this node's consumer diagnostics topic
	 */
	public static String topic(String nodeId) {
		return nodeId + "-consumer-inspection";
	}

	/**
	 * Samples live registrations and any discovery-side advertisements.
	 *
	 * @param context the AppRook runtime context
	 * @param topic the event bus topic
	 * @return this node's matching consumer registrations and activity
	 */
	public static NodeSample sample(Context context, String topic) {
		long observedAt = System.currentTimeMillis();
		List<Binding> bindings = context.eventBus().getLocalConsumers().keySet().stream()
				.filter(consumer -> consumer.getId() != null && consumer.getTopic() != null
						&& (topic == null || topic.equals(consumer.getTopic())))
				.map(consumer -> binding(consumer, null)).sorted(BINDING_ORDER).toList();
		var registry = discoveryRegistry(context);
		List<ConsumerRecord> advertised = registry == null ? List.of() : registry.subscriptions().stream()
				.filter(record -> topic == null || topic.equals(record.topic())).toList();
		return new NodeSample(context.id(), observedAt, bindings, advertised);
	}

	static Buffer maintenanceReport(Context context) {
		long observedAt = System.currentTimeMillis();
		var reasons = new ArrayList<String>();
		var bindings = new ArrayList<Binding>();
		var candidates = context.eventBus().getLocalConsumers().keySet().stream().filter(consumer -> !consumer.isSystem()
				&& consumer.getId() != null && consumer.getTopic() != null).limit(MAX_BINDINGS + 1L).toList();
		if (candidates.size() > MAX_BINDINGS) reasons.add(BINDING_LIMIT);
		boolean clustered = context.cluster() != null;
		for (var consumer : candidates.subList(0, Math.min(candidates.size(), MAX_BINDINGS))) {
			if (consumer.getTopic().length() > MAX_TOPIC_LENGTH || consumer.getId().length() > MAX_ID_LENGTH) {
				if (!reasons.contains(BINDING_FIELD_LIMIT)) reasons.add(BINDING_FIELD_LIMIT);
			} else {
				bindings.add(binding(consumer, clustered));
			}
		}
		bindings.sort(BINDING_ORDER);
		var advertised = maintenanceAdvertisements(discoveryRegistry(context), reasons);
		var report = new NodeSample(context.id(), observedAt, bindings, advertised, true, reasons);
		try {
			return Buffer.buffer(Json.encodeToBytes(report, MAINTENANCE_MAX_BYTES));
		} catch (JsonEncodeException tooLarge) {
			var incomplete = new NodeSample(context.id(), observedAt, List.of(), List.of(), true, List.of(REPORT_SIZE_LIMIT));
			return Buffer.buffer(Json.encodeToBytes(incomplete, MAINTENANCE_MAX_BYTES));
		}
	}

	private static List<ConsumerRecord> maintenanceAdvertisements(EventBusRegistryService registry, List<String> reasons) {
		if (registry == null) return List.of();
		var sample = registry.sampleSubscriptions(MAX_ADVERTISEMENTS + 1);
		if (sample.isEmpty()) {
			reasons.add("consumer_advertisements_unavailable");
			return List.of();
		}
		var records = sample.get();
		if (records.size() > MAX_ADVERTISEMENTS) reasons.add("consumer_advertisement_limit");
		var reported = new ArrayList<ConsumerRecord>();
		for (var record : records.subList(0, Math.min(records.size(), MAX_ADVERTISEMENTS))) {
			if (record.topic().length() > MAX_TOPIC_LENGTH || record.nodeId().length() > MAX_ID_LENGTH) {
				if (!reasons.contains("consumer_advertisement_field_limit")) reasons.add("consumer_advertisement_field_limit");
			} else {
				reported.add(record);
			}
		}
		return reported;
	}

	private static EventBusRegistryService discoveryRegistry(Context context) {
		return context.cluster() != null && context.getAttributes() != null
				&& Boolean.TRUE.equals(context.getAttributes().get("isHttpDiscoveryServer"))
				? context.cluster().getDiscoverySpi().getEventBusRegistryService() : null;
	}

	private static Binding binding(Consumer consumer, Boolean clustered) {
		var traffic = consumer.traffic();
		return new Binding(consumer.getId(), consumer.getTopic(), traffic.registeredAt(), traffic.snapshot(), clustered);
	}

	/**
	 * Per-node observation in Unix epoch milliseconds.
	 *
	 * @param nodeId the node identifier
	 * @param observedAt the observation time in epoch milliseconds
	 * @param bindings the listener bindings included in the report
	 * @param advertised whether the route is advertised to the cluster
	 * @param applicationOnly whether system bindings were excluded
	 * @param maintenanceReasons source-side coverage limits for the application-only report
	 */
	public record NodeSample(String nodeId, long observedAt, List<Binding> bindings, List<ConsumerRecord> advertised,
			@JsonInclude(JsonInclude.Include.NON_NULL) Boolean applicationOnly,
			@JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> maintenanceReasons) {
		public NodeSample(String nodeId, long observedAt, List<Binding> bindings, List<ConsumerRecord> advertised) {
			this(nodeId, observedAt, bindings, advertised, null, List.of());
		}

		public NodeSample {
			maintenanceReasons = maintenanceReasons == null ? List.of() : List.copyOf(maintenanceReasons);
		}

		/** {@return whether a missing application binding could have been omitted by a source limit} */
		public boolean bindingsIncomplete() {
			return maintenanceReasons.stream().anyMatch(reason -> BINDING_LIMIT.equals(reason)
					|| BINDING_FIELD_LIMIT.equals(reason) || REPORT_SIZE_LIMIT.equals(reason));
		}
	}

	/**
	 * A local registration and its lifetime metrics.
	 *
	 * @param consumerId the identifier of the event bus consumer
	 * @param topic the event bus topic
	 * @param registeredAt the registration time in epoch milliseconds
	 * @param metrics the measurements returned in the report
	 * @param clustered whether this application binding has cluster scope
	 */
	public record Binding(String consumerId, String topic, long registeredAt, Metrics metrics,
			@JsonInclude(JsonInclude.Include.NON_NULL) Boolean clustered) {
		public Binding(String consumerId, String topic, long registeredAt, Metrics metrics) {
			this(consumerId, topic, registeredAt, metrics, null);
		}
	}

	/**
	 * Counters and timing sums in nanoseconds so observations can be combined without rounding.
	 *
	 * @param received the number of received items
	 * @param processed the number of processed items
	 * @param errors the number of recorded errors
	 * @param messagesInWindow the number of messages counted during the window
	 * @param processingNanos the accumulated processing time in nanoseconds
	 * @param maxProcessingNanos the longest recorded processing time in nanoseconds
	 * @param replies the number of replies
	 * @param replyNanos the accumulated reply time in nanoseconds
	 */
	public record Metrics(long received, long processed, long errors, long messagesInWindow, long processingNanos,
			long maxProcessingNanos, long replies, long replyNanos) {}
}
