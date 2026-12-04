package com.approok.core.socket.tcp;

/**
 * 
 */

import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.type.ProxyType;

import java.util.Objects;

/** Host, port, and mode settings for a client-side network proxy. */
public class ProxyConfig {

	/**
	 * The default proxy type (HTTP)
	 */
	public static final ProxyType DEFAULT_TYPE = ProxyType.HTTP;

	/**
	 * The default port for proxy connect = 3128
	 *
	 * 3128 is the default port for e.g. Squid
	 */
	public static final int DEFAULT_PORT = 3128;

	/**
	 * The default hostname for proxy connect = "localhost"
	 */
	public static final String DEFAULT_HOST = "localhost";

	private String host;
	private int port;
	private String username =null;
	private String password =null;
	private ProxyType type;

	/**
	 * Default constructor.
	 */
	public ProxyConfig() {
		host = DEFAULT_HOST;
		port = DEFAULT_PORT;
		type = DEFAULT_TYPE;
	}

	/**
	 * Copy constructor.
	 *
	 * @param other the options to copy
	 */
	public ProxyConfig(ProxyConfig other) {
		host = other.getHost();
		port = other.getPort();
		username = other.getUsername();
		password = other.getPassword();
		type = other.getType();
	}

	/**
	 * Create options from JSON.
	 *
	 * @param json the JSON
	 */
	public ProxyConfig(JsonObject json) {
		host = json.getString("host");
		port = json.getInteger("port");
		username = json.getString("username");
		password = json.getString("password");
		type = ProxyType.valueOf(json.getString("type"));
	}

	/**
	 * Convert to JSON
	 *
	 * @return the JSON
	 */
	public JsonObject toJson() {
		return new JsonObject(Json.encode(this));
	}

	/**
	 * Get proxy host.
	 *
	 * @return proxy hosts
	 */
	public String getHost() {
		return host;
	}

	/**
	 * Set proxy host.
	 *
	 * @param host the proxy host to connect to
	 * @return a reference to this, so the API can be used fluently
	 */
	public ProxyConfig setHost(String host) {
		Objects.requireNonNull(host, "Proxy host may not be null");
		this.host = host;
		return this;
	}

	/**
	 * Get proxy port.
	 *
	 * @return proxy port
	 */
	public int getPort() {
		return port;
	}

	/**
	 * Set proxy port.
	 *
	 * @param port the proxy port to connect to
	 * @return a reference to this, so the API can be used fluently
	 */
	public ProxyConfig setPort(int port) {
		if (port < 0 || port > 65535) {
			throw new IllegalArgumentException("Invalid proxy port " + port);
		}
		this.port = port;
		return this;
	}

	/**
	 * Get proxy username.
	 *
	 * @return proxy username
	 */
	public String getUsername() {
		return username;
	}

	/**
	 * Set proxy username.
	 *
	 * @param username the proxy username
	 * @return a reference to this, so the API can be used fluently
	 */
	public ProxyConfig setUsername(String username) {
		this.username = username;
		return this;
	}

	/**
	 * Get proxy password.
	 *
	 * @return proxy password
	 */
	public String getPassword() {
		return password;
	}

	/**
	 * Set proxy password.
	 *
	 * @param password the proxy password
	 * @return a reference to this, so the API can be used fluently
	 */
	public ProxyConfig setPassword(String password) {
		this.password = password;
		return this;
	}

	/**
	 * Get proxy type.
	 *
	 * <p>
	 * ProxyType can be HTTP, SOCKS4 and SOCKS5
	 *
	 * @return proxy type
	 */
	public ProxyType getType() {
		return type;
	}

	/**
	 * Set proxy type.
	 *
	 * <p>
	 * ProxyType can be HTTP, SOCKS4 and SOCKS5
	 *
	 * @param type the proxy type to connect to
	 * @return a reference to this, so the API can be used fluently
	 */
	public ProxyConfig setType(ProxyType type) {
		Objects.requireNonNull(type, "Proxy type may not be null");
		this.type = type;
		return this;
	}
}
