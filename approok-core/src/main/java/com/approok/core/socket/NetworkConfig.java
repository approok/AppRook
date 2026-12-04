package com.approok.core.socket;

import com.approok.core.Arguments;

import java.io.Serializable;

/** Base configuration for network endpoints. */
public abstract class NetworkConfig implements Serializable {

	private static final long serialVersionUID = -7875604215269431089L;

	/**
	 * Default socket send buffer size (value is {@code 1Mb})
	 */
	public static final int DEFAULT_SEND_BUFFER_SIZE = 1024 * 1024;

	/**
	 * Default socket receive buffer size (value is {@code 1Mb})
	 */
	public static final int DEFAULT_RECEIVE_BUFFER_SIZE = 1024 * 1024;

	/**
	 * The default value of traffic class
	 */
	public static final int DEFAULT_TRAFFIC_CLASS = -1;

	/**
	 * The default value of reuse address
	 */
	public static final boolean DEFAULT_REUSE_ADDRESS = true;

	/**
	 * The default value of reuse port
	 */
	public static final boolean DEFAULT_REUSE_PORT = false;

	/**
	 * The default log enabled = false
	 */
	public static final boolean DEFAULT_LOG_ENABLED = false;

	/** Send buffer size. */
	private int sendBufferSize = DEFAULT_SEND_BUFFER_SIZE;
	/** Receive buffer size. */
	private int receiveBufferSize = DEFAULT_RECEIVE_BUFFER_SIZE;
	/** Traffic class. */
	private int trafficClass = DEFAULT_TRAFFIC_CLASS;
	/** Reuse address. */
	private boolean reuseAddress = DEFAULT_REUSE_ADDRESS;
	/** Log activity. */
	private boolean logActivity = DEFAULT_LOG_ENABLED;
	/** Reuse port. */
	private boolean reusePort = DEFAULT_REUSE_PORT;

	
	/** Creates a network configuration with its default settings. */
	public NetworkConfig() {
	}
	/**
	 * Copy constructor
	 *
	 * @param other the options to copy
	 */
	public NetworkConfig(NetworkConfig other) {
		this.sendBufferSize = other.getSendBufferSize();
		this.receiveBufferSize = other.getReceiveBufferSize();
		this.reuseAddress = other.isReuseAddress();
		this.reusePort = other.isReusePort();
		this.trafficClass = other.getTrafficClass();
		this.logActivity = other.logActivity;
	}

	/**
	 * Return the TCP send buffer size, in bytes.
	 *
	 * @return the send buffer size
	 */
	public int getSendBufferSize() {
		return sendBufferSize;
	}

	/**
	 * Set the TCP send buffer size
	 *
	 * @param sendBufferSize the buffers size, in bytes
	 * @return for fluently coding
	 */
	public NetworkConfig setSendBufferSize(int sendBufferSize) {
		Arguments.check(sendBufferSize > 0 || sendBufferSize == DEFAULT_SEND_BUFFER_SIZE, "sendBufferSize must be > 0");
		this.sendBufferSize = sendBufferSize;
		return this;
	}

	/**
	 * Return the TCP receive buffer size, in bytes
	 *
	 * @return the receive buffer size
	 */
	public int getReceiveBufferSize() {
		return receiveBufferSize;
	}

	/**
	 * Set the TCP receive buffer size
	 *
	 * @param receiveBufferSize the buffers size, in bytes
	 * @return for fluently coding
	 */
	public NetworkConfig setReceiveBufferSize(int receiveBufferSize) {
		Arguments.check(receiveBufferSize > 0 || receiveBufferSize == DEFAULT_RECEIVE_BUFFER_SIZE,
				"receiveBufferSize must be > 0");
		this.receiveBufferSize = receiveBufferSize;
		return this;
	}

	/**
	 * Tests whether reuse address is set.
	 *
	 * @return the value of reuse address
	 */
	public boolean isReuseAddress() {
		return reuseAddress;
	}

	/**
	 * Set the value of reuse address
	 * 
	 * @param reuseAddress the value of reuse address
	 * @return for fluently coding
	 */
	public NetworkConfig setReuseAddress(boolean reuseAddress) {
		this.reuseAddress = reuseAddress;
		return this;
	}

	/**
	 * Returns the traffic class.
	 *
	 * @return the value of traffic class
	 */
	public int getTrafficClass() {
		return trafficClass;
	}

	/**
	 * Set the value of traffic class
	 *
	 * @param trafficClass the value of traffic class
	 * @return for fluently coding
	 */
	public NetworkConfig setTrafficClass(int trafficClass) {
		Arguments.range(trafficClass, DEFAULT_TRAFFIC_CLASS, 255, "trafficClass tc must be 0 <= tc <= 255");
		this.trafficClass = trafficClass;
		return this;
	}

	/**
	 * Returns the log activity.
	 *
	 * @return true when network activity logging is enabled
	 */
	public boolean getLogActivity() {
		return logActivity;
	}

	/**
	 * Set to true to enabled network activity logging: Netty's pipeline is
	 * configured for logging on Netty's logger.
	 *
	 * @param logActivity true for logging the network activity
	 * @return for fluently coding
	 */
	public NetworkConfig setLogActivity(boolean logActivity) {
		this.logActivity = logActivity;
		return this;
	}

	/**
	 * Tests whether reuse port is set.
	 *
	 * @return the value of reuse address - only supported by native transports
	 */
	public boolean isReusePort() {
		return reusePort;
	}

	/**
	 * Set the value of reuse port.
	 * <p>
	 * This is only supported by native transports.
	 *
	 * @param reusePort the value of reuse port
	 * @return for fluently coding
	 */
	public NetworkConfig setReusePort(boolean reusePort) {
		this.reusePort = reusePort;
		return this;
	}
}
