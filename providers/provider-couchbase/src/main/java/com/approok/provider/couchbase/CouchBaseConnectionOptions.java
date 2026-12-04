package com.approok.provider.couchbase;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import com.couchbase.client.core.env.SeedNode;
import com.couchbase.client.core.util.ConnectionStringUtil;
import com.couchbase.client.java.env.ClusterEnvironment;
import com.approok.provider.core.nosql.NoSQLConnectionOptions;

/**
 * Couchbase cluster endpoint, environment and namespace configuration. Set the host and
 * SDK environment before the pool connects.
 */
public class CouchBaseConnectionOptions extends NoSQLConnectionOptions {

	/** Creates a couch base connection options with its default settings. */
	public CouchBaseConnectionOptions() {
	}

	/** Default couchbase port. */
	public static final int DEFAULT_COUCHBASE_PORT = 8091;
	/** Default couchbase management port. */
	public static final int DEFAULT_COUCHBASE_MANAGEMENT_PORT = 8091;
	private static final Pattern SEED_ADDRESS =
			Pattern.compile("(\\[[^\\[\\]]+\\]|[^\\s:/\\[\\],=?]+)(?::(\\d+)(?:/(\\d+))?)?");

	/** Hosts. */
	private List<String> hosts;

	/** Nodes. */
	private Set<SeedNode> nodes;
	/** Explicit nodes. */
	private boolean explicitNodes;

	/** Manager port. */
	private int managerPort;

	/** Bucket name. */
	private String bucketName;

	/** Collection name. */
	private String collectionName;

	/** Cluster environment. */
	private ClusterEnvironment clusterEnvironment;

	/** Builds the seed node set from configured hosts and ports. */
	@Override
	public void buildURL() {
		if (hasExplicitNodes()) {
			return;
		}
		Set<SeedNode> parsedNodes = new LinkedHashSet<>();
		if (hosts != null) {
			for (String endpoint : hosts) {
				parsedNodes.add(parseSeed(endpoint));
			}
		} else if (getHost() != null) {
			parsedNodes.add(SeedNode.create(getHost(), Optional.of(getPort()), Optional.of(getManagerPort())));
		}
		nodes = parsedNodes;
		explicitNodes = false;
	}

	String driverConnectionString() {
		if (!hasExplicitNodes() && (hosts == null || hosts.isEmpty())) {
			return getHost();
		}
		if (nodes == null || nodes.isEmpty()) {
			buildURL();
		}
		return ConnectionStringUtil.asConnectionString(nodes).original();
	}

	private boolean hasExplicitNodes() {
		return explicitNodes && !nodes.isEmpty();
	}

	private static SeedNode parseSeed(String endpoint) {
		var parts = SEED_ADDRESS.matcher(endpoint.trim());
		if (!parts.matches()) {
			throw new IllegalArgumentException("Invalid Couchbase seed address: " + endpoint);
		}
		String address = parts.group(1);
		if (address.startsWith("[")) {
			address = address.substring(1, address.length() - 1);
		}
		return SeedNode.create(address, parsePort(parts.group(2)), parsePort(parts.group(3)));
	}

	private static Optional<Integer> parsePort(String portText) {
		if (portText == null) {
			return Optional.empty();
		}
		int port = Integer.parseInt(portText);
		if (port < 1 || port > 65535) {
			throw new IllegalArgumentException("Invalid Couchbase seed port: " + portText);
		}
		return Optional.of(port);
	}

	@Override
	public CouchBaseConnectionOptions setHost(String host) {
		return (CouchBaseConnectionOptions) super.setHost(host);
	}

	@Override
	public CouchBaseConnectionOptions setPort(int port) {
		return (CouchBaseConnectionOptions) super.setPort(port);
	}

	/** {@return the hosts} */
	public List<String> getHosts() {
		return hosts;
	}

	/**
	 * Sets the Couchbase addresses used to bootstrap a cluster connection.
	 *
	 * @param hosts addresses to use during connection setup
	 */
	public void setHosts(List<String> hosts) {
		this.hosts = hosts;
		if (!hasExplicitNodes()) {
			nodes = null;
			explicitNodes = false;
		}
	}

	/** {@return the nodes} */
	public Set<SeedNode> getNodes() {
		return nodes;
	}

	/**
	 * Sets the list of nodes retained by the connection configuration.
	 *
	 * @param nodes Couchbase node names or addresses
	 */
	public void setNodes(Set<SeedNode> nodes) {
		this.nodes = nodes;
		explicitNodes = nodes != null && !nodes.isEmpty();
	}

	/** {@return the manager port} */
	public int getManagerPort() {
		return managerPort;
	}

	/**
	 * Sets the manager port.
	 *
	 * @param managerPort new manager port
	 */
	public void setManagerPort(int managerPort) {
		this.managerPort = managerPort;
	}

	/** {@return the cluster environment} */
	public ClusterEnvironment getClusterEnvironment() {
		return clusterEnvironment;
	}

	/**
	 * Sets the cluster environment.
	 *
	 * @param clusterEnvironment new cluster environment
	 */
	public void setClusterEnvironment(ClusterEnvironment clusterEnvironment) {
		this.clusterEnvironment = clusterEnvironment;
	}

	/** {@return the bucket name} */
	public String getBucketName() {
		return bucketName;
	}

	/**
	 * Sets the bucket name.
	 *
	 * @param bucketName new bucket name
	 */
	public void setBucketName(String bucketName) {
		this.bucketName = bucketName;
	}

	/** {@return the collection name} */
	public String getCollectionName() {
		return collectionName;
	}

	/**
	 * Sets the collection name.
	 *
	 * @param collectionName new collection name
	 */
	public void setCollectionName(String collectionName) {
		this.collectionName = collectionName;
	}

	private static final long serialVersionUID = -1849163394349667514L;
}
