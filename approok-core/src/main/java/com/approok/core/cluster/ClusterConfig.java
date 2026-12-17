package com.approok.core.cluster;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.approok.core.SslConfig;
import com.approok.core.app.AppRookApplication;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.socket.spi.CommunicationSpi;
import com.approok.core.socket.spi.CommunicationSpiConfig;

import java.io.Serializable;

/**
 * Cluster Configuration for clustered {@link AppRookApplication}
 * 
 * @author Muharrem ugurelli
 */
public class ClusterConfig implements Serializable {

	private static final long serialVersionUID = 8057012580035990866L;

	/**
	 * Default cluster name = "WILABS_DEFAULT_CLUSTER"
	 */
	public static final String DEFAULT_CLUSTER_NAME = "WILABS_DEFAULT_CLUSTER";

	/**
	 * Default connection lost delay in milliseconds = 4000
	 * <p>
	 * If any socket is disconnected, the Cluster waits for reconnections during the
	 * delay time.
	 * <p>
	 * Total reconnection times in {@link CommunicationSpiConfig } and
	 * {@link com.approok.core.cluster.discovery.DiscoveryConfig} must be less than this delay.
	 */
	private static final long DEFAUILT_CONNECTION_LOST_DELAY = 4000;

	/** TLS configuration. */
	private SslConfig sslConfiguration;

	/** Cluster name. */
	private String clusterName;

	/** Explicit deployment identity. */
	private String clusterId;

	/** Discovery spi configuration. */
	private DiscoveryConfig discoverySpiConfig;

	/** Communication spi configuration. */
	private CommunicationSpiConfig communicationSpiConfig;

	/** Connection lost delay. */
	private long connectionLostDelay = DEFAUILT_CONNECTION_LOST_DELAY;

	/** Creates a cluster configuration with its default settings. */
	public ClusterConfig() {
		// for Json
	}

	/**
	 * Creates a cluster configuration from the supplied input.
	 *
	 * @param config JSON object containing the configuration
	 * @return the resulting cluster configuration
	 */
	public static ClusterConfig of(JsonObject config) {

		ClusterConfig clusterConfiguration = Json.decodeValue(config.encode(), ClusterConfig.class);
		return clusterConfiguration;
	}

	/**
	 * Creates a cluster configuration with the supplied cluster name.
	 *
	 * @param clusterName cluster name
	 */
	public ClusterConfig(String clusterName) {
		setClusterName(clusterName);
	}

	/**
	 * Creates a cluster configuration with the default settings.
	 *
	 * @return the resulting cluster configuration
	 */
	public static ClusterConfig defaultConfiguration() {
		ClusterConfig clusterConfiguration = new ClusterConfig(DEFAULT_CLUSTER_NAME);
		return clusterConfiguration;
	}

	/** {@return the cluster name} */
	public String getClusterName() {
		return clusterName;
	}

	/**
	 * Sets the cluster name.
	 *
	 * @param clusterName cluster name
	 * @return this cluster configuration
	 */
	public ClusterConfig setClusterName(String clusterName) {
		this.clusterName = clusterName;
		return this;
	}

	/** {@return the configured deployment identity, or {@code null} if unset} */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public String getClusterId() {
		return clusterId;
	}

	/**
	 * Supplies the stable deployment identity stored in the {@code clusterId} JSON property.
	 * Use a canonical lowercase UUID and keep it when renaming the cluster. The supplied
	 * value is stored as written for validation when it is used for cluster TLS.
	 *
	 * @param clusterId the deployment identity, or {@code null} to leave it unset
	 * @return this cluster configuration
	 */
	public ClusterConfig setClusterId(String clusterId) {
		this.clusterId = clusterId;
		return this;
	}

	/**
	 * Returns the TLS settings for cluster communication and discovery.
	 *
	 * @return the TLS configuration
	 */
	public SslConfig getSslConfiguration() {
		if (this.sslConfiguration == null) {
			this.sslConfiguration = new SslConfig();
		}
		return sslConfiguration;
	}

	/**
	 * Sets the TLS settings for cluster communication and discovery.
	 *
	 * @param sslConfiguration TLS configuration
	 * @return this cluster configuration
	 */
	public ClusterConfig setSslConfiguration(SslConfig sslConfiguration) {
		this.sslConfiguration = sslConfiguration;
		return this;
	}

	/**
	 * Get the {@link CommunicationSpi} configuration
	 *
	 * @return the communication spi configuration
	 */
	public CommunicationSpiConfig getCommunicationSpiConfig() {
		if (communicationSpiConfig == null) {
			communicationSpiConfig = new CommunicationSpiConfig(CommunicationSpiConfig.DEFAULT_SERVER_ADDRESS);
		}
		return communicationSpiConfig;
	}

	/**
	 * Set the {@link CommunicationSpi} configuration
	 *
	 * @param communicationSpiConfig new communication spi configuration
	 * @return this cluster configuration
	 */
	public ClusterConfig setCommunicationSpiConfig(CommunicationSpiConfig communicationSpiConfig) {
		this.communicationSpiConfig = communicationSpiConfig;
		return this;
	}

	/**
	 * Get the {@link DiscoveryConfig} configuration
	 *
	 * @return the discovery spi configuration
	 */
	public DiscoveryConfig getDiscoverySpiConfig() {

		if (discoverySpiConfig == null) {
			discoverySpiConfig = new DiscoveryConfig(DiscoveryConfig.DEFAULT_SERVER_ADDRESS);
		}
		return discoverySpiConfig;
	} 
 
	/**
	 * Set the {@link DiscoveryConfig} configuration
	 *
	 * @param discoverySpiConfig new discovery spi configuration
	 * @return this cluster configuration
	 */
	public ClusterConfig setDiscoverySpiConfig(DiscoveryConfig discoverySpiConfig) {
		this.discoverySpiConfig = discoverySpiConfig;
		return this;
	}

	/**
	 * Get the connection lost delay time
	 * <p>
	 * If any socket is disconnected, the Cluster waits for reconnections during the
	 * delay time.
	 * <p>
	 * Total reconnection times in {@link CommunicationSpiConfig } and
	 * {@link com.approok.core.cluster.discovery.DiscoveryConfig} must be less than this delay.
	 *
	 * @return the connection lost delay
	 */
	public long getConnectionLostDelay() {
		return connectionLostDelay;
	}

	/**
	 * Set the connection lost delay time
	 * <p>
	 * If any socket is disconnected, the Cluster waits for reconnections during the
	 * delay time.
	 * <p>
	 * Total reconnection times in {@link CommunicationSpiConfig } and
	 * {@link com.approok.core.cluster.discovery.DiscoveryConfig} must be less than this delay.
	 *
	 * @param connectionLostDelay new connection lost delay
	 */
	public void setConnectionLostDelay(long connectionLostDelay) {
		this.connectionLostDelay = connectionLostDelay;
	}

}
