package com.approok.web.config;

import java.io.Serializable;
import java.util.List;

/**
 * Settings for the WebSocket upgrade path and its required permissions. Set the path and access
 * requirements before creating the server's WebSocket pipeline.
 */
public class HttpWebSocketConfig implements Serializable {

	/** Creates a HTTP WebSocket configuration with its default settings. */
	public HttpWebSocketConfig() {
	}

	private static final long serialVersionUID = 250092814213165184L;

	/**
	 * The default WebSocket path == {@code  'ws'}
	 */
	public static final String DEFAULT_WEB_SOCKET_PATH = "/ws";

	/** Path used for WebSocket upgrades. */
	private String webSocketPath = DEFAULT_WEB_SOCKET_PATH;
	/** Permissions. */
	private List<String> permissions;

	/**
	 * Gets web socket root path
	 *
	 * @return the path used for WebSocket upgrades
	 */
	public String getWebSocketPath() {
		return webSocketPath;
	}

	/**
	 * Sets the URL path used for WebSocket upgrade.
	 * @param webSocketPath upgrade path
	 */
	public void setWebSocketPath(String webSocketPath) {
		this.webSocketPath = webSocketPath;
	}

	/**
	 * Returns configured permission values for the WebSocket endpoint.
	 *
	 * @return permission list, or {@code null} if unset
	 */
	public List<String> getPermissions() {
		return permissions;
	}

	/**
	 * Stores the supplied permission list by reference.
	 *
	 * @param permissions permission values to configure
	 */
	public void setPermissions(List<String> permissions) {
		this.permissions = permissions;
	}

}
