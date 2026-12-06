package com.approok.core.socket.tcp;

import com.approok.core.tls.SSLNetworkConfig;

/** Configuration for a TCP server that accepts AppRook connections. */
public class TCPServerConfig extends AbstractTCPServerConfig {

	private static final long serialVersionUID = 1335286802873347499L;

	private int maxInboundFrameBytes;

	/** {@return the inbound serialized frame limit, or zero for legacy behavior} */
	public int getMaxInboundFrameBytes() {
		return maxInboundFrameBytes;
	}

	/**
	 * Sets the maximum serialized body size, excluding the TCP delimiter.
	 *
	 * @param maxInboundFrameBytes positive byte limit, or zero to leave the legacy transport limit unset
	 * @return this configuration
	 */
	public TCPServerConfig setMaxInboundFrameBytes(int maxInboundFrameBytes) {
		if (maxInboundFrameBytes < 0) throw new IllegalArgumentException("TCP frame limit cannot be negative");
		this.maxInboundFrameBytes = maxInboundFrameBytes;
		return this;
	}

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
		if (other instanceof TCPServerConfig server) maxInboundFrameBytes = server.maxInboundFrameBytes;
	}

}
