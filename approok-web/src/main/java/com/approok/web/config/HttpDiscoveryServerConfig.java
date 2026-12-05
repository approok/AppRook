package com.approok.web.config;



/**
 * HTTP listener settings specialized for the discovery service. Defaults select the discovery
 * port and route prefix and set how many missed heartbeats remove a node.
 */
public class HttpDiscoveryServerConfig extends HttpServerConfig {

	/** Creates a HTTP discovery server configuration with its default settings. */
	public HttpDiscoveryServerConfig() {
	}

	private static final long serialVersionUID = 1L;

	/** Default bind address for HTTP discovery. */
	public static final String DEFAULT_HTTP_DISCOVERY_SERVER_HOST = "0.0.0.0";

	/** Default TCP port for HTTP discovery. */
	public static final int DEFAULT_HTTP_DISCOVERY_SERVER_PORT = 8381;

	/** Default HTTP path prefix for discovery. */
	public static final String DEFAULT_HTTP_DISCOVERY_SERVER_ROOT_PATH = "/dsc";

	/** Default missed heartbeat threshold for a member to be considered departed. */
	public static final int DEFAULT_NUMBER_OF_LOST_HEARTBEAT_TO_LEFT_NODE = 1;

	/** Host. */
	private String host = DEFAULT_HTTP_DISCOVERY_SERVER_HOST;
	/** Port. */
	private int port = DEFAULT_HTTP_DISCOVERY_SERVER_PORT;
	/** Application route prefix. */
	private String rootPath = DEFAULT_HTTP_DISCOVERY_SERVER_ROOT_PATH;
	/** Number of lost heartbeats to left node. */
	private int numberOfLostHeartbeatsToLeftNode = DEFAULT_NUMBER_OF_LOST_HEARTBEAT_TO_LEFT_NODE;

	/** Default time allowed for an active join to complete its communication mesh. */
	public static final long DEFAULT_JOIN_TIMEOUT_MILLIS = 60_000;
	private long joinTimeoutMillis = DEFAULT_JOIN_TIMEOUT_MILLIS;

	/** {@return the time allowed for an active join, in milliseconds} */
	public long getJoinTimeoutMillis() {
		return joinTimeoutMillis;
	}

	/**
	 * Sets the time allowed after a join begins connecting to the mesh.
	 * @param joinTimeoutMillis positive timeout in milliseconds
	 * @return this configuration
	 */
	public HttpDiscoveryServerConfig setJoinTimeoutMillis(long joinTimeoutMillis) {
		if (joinTimeoutMillis <= 0) throw new IllegalArgumentException("joinTimeoutMillis must be positive");
		this.joinTimeoutMillis = joinTimeoutMillis;
		return this;
	}

	/**
	 * Gets the HTTP discovery server host
	 *
	 * @return the host
	 */
	@Override
	public String getHost() {
		return host;
	}

	/**
	 * Sets the HTTP discovery server host
	 * 
	 * @return for fluently coding
	 */
	@Override
	public HttpDiscoveryServerConfig setHost(String host) {
		this.host = host;
		return this;
	}

	/**
	 * Gets the HTTP discovery server port
	 *
	 * @return the port
	 */
	@Override
	public int getPort() {
		return port;
	}

	/**
	 * Sets the HTTP discovery server port
	 * 
	 * @return for fluently coding
	 */
	@Override
	public HttpDiscoveryServerConfig setPort(int port) {
		this.port = port;
		return this;
	}

	/**
	 * Gets the HTTP discovery server root path
	 *
	 * @return the application route prefix
	 */
	@Override
	public String getRootPath() {
		return rootPath;
	}

	/**
	 * Sets the HTTP discovery server root path
	 * 
	 * @return for fluently coding
	 */
	@Override
	public HttpDiscoveryServerConfig setRootPath(String rootPath) {
		this.rootPath = rootPath;
		return this;
	}

	/**
	 * Gets how many heartbeats lost to left a node from the cluster
	 *
	 * @return the number of lost heartbeats to left node
	 */

	public int getNumberOfLostHeartbeatsToLeftNode() {
		return numberOfLostHeartbeatsToLeftNode;
	}

	/**
	 * Sets the number of missed heartbeats used by departure detection.
	 * @param numberOfLostHeartbeatsToLeftNode missed heartbeat threshold
	 */
	public void setNumberOfLostHeartbeatsToLeftNode(int numberOfLostHeartbeatsToLeftNode) {
		this.numberOfLostHeartbeatsToLeftNode = numberOfLostHeartbeatsToLeftNode;
	}
}
