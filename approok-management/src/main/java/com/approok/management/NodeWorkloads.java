package com.approok.management;

import java.util.concurrent.CompletableFuture;

import com.approok.core.app.AppRookApplication;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.JsonObject;

/** Collects the three workload inventories from exactly one node. */
record NodeWorkloads(String nodeId, JsonObject consumers, JsonObject http, JsonObject tcp) {
	static CompletableFuture<NodeWorkloads> inspect(AppRookApplication app, ClusterNode node) {
		var consumers = new ConsumerInspection(app).inspectNode(node)
				.thenApply(sample -> sample.envelope().put("consumers", sample.summaries()));
		var http = new HttpServerInspection(app).inspectNode(node)
				.thenApply(sample -> sample.envelope().put("servers", sample.servers()));
		var tcp = new TCPServerInspection(app).inspectNode(node)
				.thenApply(sample -> sample.envelope().put("servers", sample.servers()));
		return CompletableFuture.allOf(consumers, http, tcp)
				.thenApply(ignored -> new NodeWorkloads(node.id(), consumers.join(), http.join(), tcp.join()));
	}

	JsonObject json() {
		return new JsonObject().put("nodeId", nodeId).put("consumers", consumers).put("http", http).put("tcp", tcp);
	}
}
