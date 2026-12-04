package com.approok.management;

import static com.approok.management.ManagementUserRepository.ADMIN_AUTHORITY;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.Semaphore;

import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.web.AbstractController;
import com.approok.web.HttpMethod;
import com.approok.web.HttpUtil;
import com.approok.web.Service;
import com.approok.web.ServiceMethod;
import com.approok.web.http.HttpRoutingContext;

import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpResponseStatus;

/** Exposes current cluster membership and node health to administrators. */
@Service(rootPath = "nodes", version = "2.0.4")
public class ControllerNodes extends AbstractController {
	private final Semaphore maintenanceRequests = new Semaphore(2);

	/** Creates the controller for cluster node inspection routes. */
	public ControllerNodes() {
	}

	/**
	 * Returns node summaries from the current membership view.
	 *
	 * @param context the AppRook runtime context
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "list", authorities = ADMIN_AUTHORITY)
	public void list(HttpRoutingContext context) {
		var inspection = new ClusterInspection(application());
		var response = new JsonObject().put("observedAt", System.currentTimeMillis())
				.put("nodes", new JsonArray(inspection.members().stream().map(inspection::describe).toList()));
		respond(context, HttpResponseStatus.OK, response);
	}

	/**
	 * Returns one member and the result of a fresh health probe.
	 *
	 * @param context the AppRook runtime context
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "detail", authorities = ADMIN_AUTHORITY)
	public void detail(HttpRoutingContext context) {
		var inspection = new ClusterInspection(application());
		ClusterNode node = requestedNode(context, inspection);
		if (node == null) {
			return;
		}
		long observedAt = System.currentTimeMillis();
		JsonObject summary = inspection.describe(node);
		inspection.probe(node).thenAccept(health -> respond(context, HttpResponseStatus.OK,
				new JsonObject().put("observedAt", observedAt).put("node", summary).put("health", health.toJson())));
	}

	/**
	 * Samples only the selected node's consumer registrations and listeners.
	 *
	 * @param context the AppRook runtime context
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "workloads", authorities = ADMIN_AUTHORITY)
	public void workloads(HttpRoutingContext context) {
		var app = application();
		ClusterNode node = requestedNode(context, new ClusterInspection(app));
		if (node == null) {
			return;
		}
		NodeWorkloads.inspect(app, node).thenAccept(sample -> respond(context, HttpResponseStatus.OK, sample.json()));
	}

	/** Returns the observed impact of taking a member out of service. */
	@ServiceMethod(method = HttpMethod.GET, path = "maintenance-impact", authorities = ADMIN_AUTHORITY)
	public void maintenanceImpact(HttpRoutingContext context) {
		String id = context.request().getParam("nodeId");
		if (id == null || id.isBlank() || id.length() > 128) {
			respond(context, HttpResponseStatus.BAD_REQUEST, new JsonObject().put("error", "invalid_node_id"));
			return;
		}
		if (!maintenanceRequests.tryAcquire()) {
			respond(context, HttpResponseStatus.SERVICE_UNAVAILABLE, new JsonObject().put("error", "maintenance_inspection_busy"));
			return;
		}
		try {
			new MaintenanceImpact(application()).inspect(id, System.currentTimeMillis()).whenComplete((snapshot, failure) -> {
				maintenanceRequests.release();
				if (failure != null) {
					respond(context, HttpResponseStatus.SERVICE_UNAVAILABLE, new JsonObject().put("error", "maintenance_inspection_unavailable"));
				} else if (snapshot == null) {
					respond(context, HttpResponseStatus.NOT_FOUND, new JsonObject().put("error", "node_not_found"));
				} else {
					respond(context, HttpResponseStatus.OK, snapshot);
				}
			});
		} catch (RuntimeException failure) {
			maintenanceRequests.release();
			respond(context, HttpResponseStatus.SERVICE_UNAVAILABLE, new JsonObject().put("error", "maintenance_inspection_unavailable"));
		}
	}

	/**
	 * Returns the probe results as the legacy JSON array.
	 *
	 * @param context the AppRook runtime context
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "healthCheck", authorities = ADMIN_AUTHORITY)
	public void healthCheck(HttpRoutingContext context) {
		probeHealth(context, false);
	}

	/**
	 * Returns probe results with the observation time and partial-result status.
	 *
	 * @param context the AppRook runtime context
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "health", authorities = ADMIN_AUTHORITY)
	public void health(HttpRoutingContext context) {
		probeHealth(context, true);
	}

	private void probeHealth(HttpRoutingContext context, boolean includeMetadata) {
		var inspection = new ClusterInspection(application());
		List<ClusterNode> nodes;
		if (context.request().hasParam("nodeId")) {
			ClusterNode node = requestedNode(context, inspection);
			if (node == null) {
				return;
			}
			nodes = List.of(node);
		} else {
			nodes = inspection.members();
		}
		long observedAt = System.currentTimeMillis();
		inspection.probeAll(nodes).thenAccept(probes -> {
			var results = new JsonArray(probes.stream().map(ClusterInspection.Probe::toJson).toList());
			if (includeMetadata) {
				respond(context, HttpResponseStatus.OK, new JsonObject().put("observedAt", observedAt)
						.put("partial", probes.stream().anyMatch(probe -> !"healthy".equals(probe.status())))
						.put("nodes", results));
			} else {
				context.response().headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store");
				HttpUtil.endResponse(context.response(), HttpResponseStatus.OK, results);
			}
		});
	}

	/**
	 * Returns the legacy host summary using the bounded node health probes.
	 *
	 * @param context the AppRook runtime context
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "getAllHosts", authorities = ADMIN_AUTHORITY)
	public void getAllHosts(HttpRoutingContext context) {
		var inspection = new ClusterInspection(application());
		List<ClusterNode> nodes = inspection.members();
		inspection.probeAll(nodes).thenAccept(probes -> {
			var hosts = new LinkedHashMap<String, JsonObject>();
			for (int i = 0; i < nodes.size(); i++) {
				ClusterNode node = nodes.get(i);
				var runtime = probes.get(i).runtime();
				String host = runtime == null ? null : runtime.hostName();
				if (host == null || host.isBlank()) {
					host = node.addresses() == null || node.addresses().isEmpty()
							? node.name() : node.addresses().iterator().next();
				}
				if (host == null || host.isBlank()) {
					host = node.id();
				}
				JsonObject entry = hosts.get(host);
				if (entry == null) {
					entry = new JsonObject().put("host", node.addresses()).put("computerName", host)
							.put("OS", runtime == null ? null : runtime.osName())
							.put("processorArch", runtime == null ? null : runtime.osArch())
							.put("processorLevel", null).put("processorId", null)
							.put("numberOfProcessors", runtime == null ? null : String.valueOf(runtime.availableProcessors()))
							.put("numberOfApp", 0);
					hosts.put(host, entry);
				}
				entry.put("numberOfApp", entry.getInteger("numberOfApp") + 1);
			}
			context.response().headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store");
			HttpUtil.endResponse(context.response(), HttpResponseStatus.OK, new JsonArray(List.copyOf(hosts.values())));
		});
	}

	private static ClusterNode requestedNode(HttpRoutingContext context, ClusterInspection inspection) {
		String id = context.request().getParam("nodeId");
		if (id == null || id.isBlank()) {
			respond(context, HttpResponseStatus.BAD_REQUEST, new JsonObject().put("error", "nodeId_required"));
			return null;
		}
		ClusterNode node = inspection.member(id);
		if (node == null) {
			respond(context, HttpResponseStatus.NOT_FOUND, new JsonObject().put("error", "node_not_found"));
		}
		return node;
	}

	private static void respond(HttpRoutingContext context, HttpResponseStatus status, JsonObject response) {
		context.response().headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store");
		HttpUtil.endResponse(context.response(), status, response);
	}
}
