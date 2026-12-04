package com.approok.management;

import java.util.List;

import com.approok.core.json.Json;
import com.approok.core.type.NodeType;
import com.approok.web.AbstractController;
import com.approok.web.HttpMethod;
import com.approok.web.HttpUtil;
import com.approok.web.Service;
import com.approok.web.ServiceMethod;
import com.approok.web.http.HttpRoutingContext;

import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpResponseStatus;

/** Describes enabled history queries without returning storage locations or key settings. */
@Service(rootPath = "traffic", version = "1.0.0")
public class ControllerTrafficHistory extends AbstractController {
	private final TrafficTrendService trends;
	private final GatewayUniqueIpService uniqueIp;

	ControllerTrafficHistory(TrafficTrendService trends, GatewayUniqueIpService uniqueIp) {
		this.trends = trends;
		this.uniqueIp = uniqueIp;
	}

	/**
	 * Returns the available historical traffic sources and bucket resolutions.
	 *
	 * @param context the request and response for the capabilities report
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "history-capabilities", authorities = ManagementUserRepository.ADMIN_AUTHORITY)
	public void capabilities(HttpRoutingContext context) {
		context.response().headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store");
		application().runOnWorker(ignored -> {
			var policy = trends == null ? null : trends.config();
			var trend = policy == null ? null : new Trend(policy.pollIntervalMs(), policy.maxQueryBuckets(), TrafficTrendStore.MAX_QUERY_POINTS,
					policy.tiers().stream().map(tier -> new Tier(tier.resolutionSeconds(), tier.retentionSeconds())).toList());
			var nodes = new ClusterInspection(application()).members().stream()
					.map(node -> new Node(node.id(), node.name(), node.nodeType() == NodeType.GatewayApp)).toList();
			var ips = uniqueIp == null ? null : uniqueIp.configuration();
			HttpUtil.endResponse(context.response(), HttpResponseStatus.OK, Json.encode(new Capabilities(System.currentTimeMillis(), trend, ips, nodes)));
		});
	}

	/**
	 * Describes one available traffic resolution and its retention.
	 */
	private record Tier(int resolutionSeconds, long retentionSeconds) {}
	/**
	 * Summarizes the available traffic resolutions and query limits.
	 */
	private record Trend(int pollIntervalMs, int maxQueryBuckets, int maxQueryPoints, List<Tier> tiers) {}
	/**
	 * Identifies a node available for traffic inspection and marks gateways.
	 */
	private record Node(String nodeId, String name, boolean gateway) {}
	/**
	 * Lists the traffic history and source-address reports available to the UI.
	 */
	private record Capabilities(long observedAt, Trend trends, GatewayUniqueIpService.Configuration uniqueIp, List<Node> nodes) {}
}
