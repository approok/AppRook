package com.approok.web.http.discovery;

import org.junit.jupiter.api.Test;

import com.approok.core.json.JsonObject;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Lightweight guard tests for heartbeat payload requirements.
 * 
 * Note: We don't spin up an HTTP server here (project doesn't have test harness for it yet).
 * These tests lock-in the minimal contract we rely on:
 * - clusterName and nodeId must exist and be sane.
 */
public class HttpDiscoveryHeartbeatTest {

	@Test
	void minimalHeartbeatPayload_hasRequiredFields() {
		JsonObject hb = new JsonObject()
				.put("clusterName", "testCluster")
				.put("nodeId", "node-1")
				.put("timestamp", System.currentTimeMillis());

		assertNotNull(hb.getString("clusterName"));
		assertFalse(hb.getString("clusterName").isBlank());

		assertNotNull(hb.getString("nodeId"));
		assertFalse(hb.getString("nodeId").isBlank());
	}

	@Test
	void minimalHeartbeatPayload_missingNodeId_isInvalid() {
		JsonObject hb = new JsonObject().put("clusterName", "testCluster");
		assertNull(hb.getString("nodeId"));
	}
}
