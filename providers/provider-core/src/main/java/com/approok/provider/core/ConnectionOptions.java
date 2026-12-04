package com.approok.provider.core;

import java.io.Serializable;
import java.util.Properties;

import com.approok.provider.core.sql.types.LetterCaseType;

/**
 * Stores endpoint, credentials, and driver settings for a provider. Extend it for a backend that
 * needs additional settings and supply its connection URL construction.
 */
public abstract class ConnectionOptions implements Serializable {

	private static final long serialVersionUID = 4787739529056099801L;

	/** Host. */
	private String host;
	/** Port. */
	private int port;
	/** User. */
	private String user;
	/** Password or encoded verifier used by this operation. */
	private String password;
	/** Database name. */
	private String database;
	/** Additional driver properties. */
	private Properties configurationProperties;
	/** Connection URL. */
	private String connectionURL;
	/** TCP keaap alive. */
	private boolean tcpKeaapAlive = true;
	/** Creates an empty configuration with TCP keepalive enabled. */
	public ConnectionOptions() {

	}

	/** Builds and stores the concrete provider's connection URL from the current options. */
	public abstract void buildURL();

	/** {@return the host} */
	public String getHost() {
		return host;
	}

	/**
	 * Sets the host.
	 *
	 * @param host new host
	 * @return this connection options
	 */
	public ConnectionOptions setHost(String host) {
		this.host = host;
		return this;
	}

	/** {@return the port} */
	public int getPort() {
		return port;
	}

	/**
	 * Sets the port.
	 *
	 * @param port new port
	 * @return this connection options
	 */
	public ConnectionOptions setPort(int port) {
		this.port = port;
		return this;
	}

	/** {@return the user} */
	public String getUser() {
		return user;
	}

	/**
	 * Sets the user.
	 *
	 * @param user new user
	 * @return this connection options
	 */
	public ConnectionOptions setUser(String user) {
		this.user = user;
		return this;
	}

	/** {@return the password or encoded verifier used by this operation} */
	public String getPassword() {
		return password;
	}

	/**
	 * Sets the password or encoded verifier used by this operation.
	 *
	 * @param password password or encoded verifier used by this operation
	 * @return this connection options
	 */
	public ConnectionOptions setPassword(String password) {
		this.password = password;
		return this;
	}

	/** {@return the database name} */
	public String getDatabase() {
		return database;
	}

	/**
	 * Sets the database name.
	 *
	 * @param database database name
	 * @return this connection options
	 */
	public ConnectionOptions setDatabase(String database) {
		this.database = database;
		return this;
	}

	/** {@return the driver properties by reference, possibly null} */
	public Properties getConfigurationProperties() {
		return configurationProperties;
	}

	/**
	 * Stores provider-specific connection properties by reference.
	 * @param configurationProperties driver properties to use
	 */
	public void setConfigurationProperties(Properties configurationProperties) {
		this.configurationProperties = configurationProperties;
	}

	/** {@return the connection URL} */
	public String getConnectionURL() {
		return connectionURL;
	}

	/**
	 * Sets the connection URL.
	 *
	 * @param connectionURL new connection URL
	 */
	public void setConnectionURL(String connectionURL) {
		this.connectionURL = connectionURL;
	}

	/** {@return whether TCP keaap alive is set} */
	public boolean isTcpKeaapAlive() {
		return tcpKeaapAlive;
	}

	/**
	 * Sets the TCP keaap alive.
	 *
	 * @param tcpKeaapAlive new TCP keaap alive
	 */
	public void setTcpKeaapAlive(boolean tcpKeaapAlive) {
		this.tcpKeaapAlive = tcpKeaapAlive;
	}

}
