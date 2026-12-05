package com.approok.management;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

import com.approok.core.app.AppRookApplication;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.Json;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.telemetry.TelemetryConfig.LiveTraffic;
import com.approok.core.traffic.TrafficDiagnostics;
import com.approok.core.traffic.TrafficDiagnostics.CountryGroup;
import com.approok.core.traffic.TrafficDiagnostics.Link;
import com.approok.core.traffic.TrafficDiagnostics.Protocol;
import com.approok.core.traffic.TrafficDiagnostics.Sample;

/** Gathers independently sampled peer traffic and restricts the map to current members. */
final class TrafficInspection {
	private final ClusterInspection cluster;

	TrafficInspection(AppRookApplication app) {
		cluster = new ClusterInspection(app);
	}

	CompletableFuture<JsonObject> snapshot() {
		long capturedAt = System.currentTimeMillis();
		var nodes = cluster.members();
		return ClusterInspection.gather(nodes.stream()
				.map(node -> cluster.request(node, TrafficDiagnostics.topic(node.id()), new JsonObject(),
						payload -> decode(node.id(), payload))
						.handle((sample, error) -> new Observation(node.id(), sample,
								error == null ? null : failureStatus(error))))
				.toList()).thenApply(reports -> describe(capturedAt, nodes, reports));
	}

	private static String failureStatus(Throwable error) {
		return TrafficDiagnostics.REPORT_TOO_LARGE.equals(error.getMessage()) ? "too_large" : ClusterInspection.failureStatus(error);
	}

	private static Sample decode(String nodeId, Buffer payload) {
		if (payload != null && payload.length() > TrafficDiagnostics.MAX_REPORT_BYTES) {
			throw new IllegalArgumentException(TrafficDiagnostics.REPORT_TOO_LARGE);
		}
		Sample sample = Json.decodeValue(payload, Sample.class);
		if (sample == null || !nodeId.equals(sample.nodeId()) || sample.links() == null
				|| sample.windowSeconds() == null || sample.bucketSeconds() == null
				|| !LiveTraffic.validWindow(sample.windowSeconds(), sample.bucketSeconds())
				|| sample.links().stream().anyMatch(link -> link == null || link.fromNodeId() == null
						|| link.toNodeId() == null || link.protocol() == null || link.total() <= 0
						|| !nodeId.equals(link.protocol() == Protocol.EVENTBUS ? link.toNodeId() : link.fromNodeId()))
				|| (sample.gatewayIngress() != null && (sample.gatewayIngress().groups() == null
						|| sample.gatewayIngress().groups().stream().anyMatch(TrafficInspection::invalidGroup)))) {
			throw new IllegalArgumentException("Invalid traffic inspection response");
		}
		return sample;
	}

	private static boolean invalidGroup(CountryGroup group) {
		return group == null || group.countryCode() == null || !group.countryCode().matches("[A-Z]{2}|PRIVATE|UNKNOWN")
				|| group.requests() <= 0 || group.uniqueIps() < 0 || group.uniqueIps() > group.requests();
	}

	private static JsonObject describe(long capturedAt, List<ClusterNode> members, List<Observation> reports) {
		var memberIds = members.stream().map(ClusterNode::id).collect(Collectors.toSet());
		var names = new HashMap<String, String>();
		members.forEach(node -> names.put(node.id(), node.name()));
		var nodes = new JsonArray();
		var links = new ArrayList<JsonObject>();
		var gatewayIngress = new JsonArray();
		var unobservedNodes = new JsonArray();
		var windows = new HashSet<Integer>();
		var buckets = new HashSet<Integer>();
		boolean partial = false;
		for (Observation observation : reports) {
			Sample sample = observation.sample();
			String nodeId = observation.nodeId();
			var node = new JsonObject().put("nodeId", nodeId).put("name", names.get(nodeId));
			nodes.add(node);
			if (sample == null) {
				partial = true;
				node.put("status", observation.error());
				unobservedNodes.add(new JsonObject().put("nodeId", nodeId).put("status", observation.error()));
				continue;
			}
			windows.add(sample.windowSeconds());
			buckets.add(sample.bucketSeconds());
			node.put("status", "observed").put("windowSeconds", sample.windowSeconds())
					.put("bucketSeconds", sample.bucketSeconds()).put("linksTruncated", sample.linksTruncated());
			partial |= sample.linksTruncated();
			for (Link link : sample.links()) {
				if (memberIds.contains(link.fromNodeId()) && memberIds.contains(link.toNodeId())
						&& !link.fromNodeId().equals(link.toNodeId())) {
					links.add(describeLink(link, sample));
				}
			}
			var ingress = sample.gatewayIngress();
			if (ingress != null) {
				var groups = new JsonArray(ingress.groups().stream().sorted(Comparator.comparing(CountryGroup::countryCode))
						.map(group -> new JsonObject().put("countryCode", group.countryCode())
								.put("uniqueIps", group.uniqueIps()).put("requests", group.requests())
								.put("requestsPerMinute", perMinute(group.requests(), sample)))
						.toList());
				boolean lowerBound = ingress.truncated() || ingress.addressUnavailable();
				long requests = ingress.groups().stream().mapToLong(CountryGroup::requests).sum();
			long uniqueIps = ingress.groups().stream().mapToLong(CountryGroup::uniqueIps).sum();
				gatewayIngress.add(new JsonObject().put("nodeId", nodeId).put("groups", groups)
						.put("windowSeconds", sample.windowSeconds()).put("bucketSeconds", sample.bucketSeconds())
						.put("requests", requests).put("requestsPerMinute", perMinute(requests, sample))
						.put("uniqueIps", uniqueIps).put("uniqueIpsLowerBound", lowerBound)
						.put("truncated", ingress.truncated()).put("addressUnavailable", ingress.addressUnavailable())
						.put("countryDataUnavailable", ingress.countryDataUnavailable())
						.put("countryData", ingress.countryData().name().toLowerCase(Locale.ROOT)));
				partial |= lowerBound || ingress.countryDataUnavailable();
			}
		}
		links.sort(Comparator.comparing((JsonObject link) -> link.getString("fromNodeId"))
				.thenComparing(link -> link.getString("toNodeId"))
				.thenComparing(link -> link.getString("protocol")));
		return new JsonObject().put("capturedAt", capturedAt).put("scope", "current_members")
				.put("windowSeconds", windows.size() == 1 ? windows.iterator().next() : null)
				.put("bucketSeconds", buckets.size() == 1 ? buckets.iterator().next() : null)
				.put("mixedWindows", windows.size() > 1 || buckets.size() > 1)
				.put("partial", partial).put("nodes", nodes).put("links", new JsonArray(links)).put("gatewayIngress", gatewayIngress)
				.put("unobservedNodes", unobservedNodes);
	}

	private static JsonObject describeLink(Link link, Sample sample) {
		String unit = switch (link.protocol()) {
			case HTTP -> "requests_per_minute";
			case EVENTBUS -> "messages_per_minute";
			case TCP -> "bytes_per_minute";
		};
		return new JsonObject().put("fromNodeId", link.fromNodeId()).put("toNodeId", link.toNodeId())
				.put("protocol", link.protocol().name()).put("unit", unit).put("total", link.total())
				.put("ratePerMinute", perMinute(link.total(), sample)).put("reportingNodeId", sample.nodeId())
				.put("windowSeconds", sample.windowSeconds()).put("bucketSeconds", sample.bucketSeconds());
	}

	private static double perMinute(long total, Sample sample) {
		return total * 60.0 / sample.windowSeconds();
	}

	/**
	 * Associates a node's live traffic report or error with the inspected node.
	 */
	private record Observation(String nodeId, Sample sample, String error) {}
}
