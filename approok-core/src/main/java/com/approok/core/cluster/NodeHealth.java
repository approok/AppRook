package com.approok.core.cluster;

import java.lang.management.ManagementFactory;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Runtime fields that a node shares in response to a cluster health probe.
 *
 * @param nodeId the node identifier
 * @param observedAt the observation time in epoch milliseconds
 * @param uptimeMs the node or process uptime in milliseconds
 * @param javaVersion the Java runtime version reported by the node
 * @param osName the operating system name
 * @param osArch the architecture reported by the operating system
 * @param availableProcessors the number of processors available to the JVM
 * @param hostName the node's reported hostname
 * @param resources the per-resource settings or readings carried by the report
 */
public record NodeHealth(String nodeId, long observedAt, long uptimeMs, String javaVersion,
		String osName, String osArch, int availableProcessors, String hostName,
		@JsonInclude(JsonInclude.Include.NON_NULL) NodeResourceSample resources) {
	/**
	 * Creates a runtime sample without optional resource data.
	 *
	 * @param nodeId the node identifier
	 * @param observedAt the observation time in epoch milliseconds
	 * @param uptimeMs the node or process uptime in milliseconds
	 * @param javaVersion the Java runtime version reported by the node
	 * @param osName the operating system name
	 * @param osArch the architecture reported by the operating system
	 * @param availableProcessors the number of processors available to the JVM
	 * @param hostName the node's reported hostname
	 */
	public NodeHealth(String nodeId, long observedAt, long uptimeMs, String javaVersion,
			String osName, String osArch, int availableProcessors, String hostName) {
		this(nodeId, observedAt, uptimeMs, javaVersion, osName, osArch, availableProcessors, hostName, null);
	}

	/**
	 * Returns the health topic for the given node ID.
	 *
	 * @param nodeId the node identifier
	 * @return the node health topic for the target node
	 */
	public static String topic(String nodeId) {
		return nodeId + "-node-health";
	}

	/**
	 * Samples the runtime of the responding JVM.
	 *
	 * @param nodeId the node identifier
	 * @return the node's current health snapshot
	 */
	public static NodeHealth sample(String nodeId) {
		return sample(nodeId, null);
	}

	/**
	 * Samples runtime health with the most recent completed resource measurement.
	 *
	 * @param nodeId the node identifier
	 * @param resources the per-resource settings or readings carried by the report
	 * @return the node's current health snapshot
	 */
	public static NodeHealth sample(String nodeId, NodeResourceSample resources) {
		String hostName = System.getenv("COMPUTERNAME");
		if (hostName == null || hostName.isBlank()) {
			hostName = System.getenv("HOSTNAME");
		}
		return new NodeHealth(nodeId, System.currentTimeMillis(), ManagementFactory.getRuntimeMXBean().getUptime(),
				Runtime.version().toString(), System.getProperty("os.name"), System.getProperty("os.arch"),
				Runtime.getRuntime().availableProcessors(), hostName, resources);
	}
}
