package com.approok.core.socket.tcp;

import com.approok.core.tls.SSLNetworkConfig;

/** Configuration for a TCP server that accepts AppRook connections. */
public class TCPServerConfig extends AbstractTCPServerConfig {

	private static final long serialVersionUID = 1335286802873347499L;

	/** Creates a TCP server configuration with its default settings. */
	public TCPServerConfig() {
	}
	
	/**
	 * Creates a TCP server configuration from the supplied instance.
	 *
	 * @param other source instance
	 */
	public TCPServerConfig(SSLNetworkConfig other) {
		super(other);
	}

}
