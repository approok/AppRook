package com.approok.core.type;

import com.approok.cache.Caching;
import com.approok.core.eventbus.EventBus;

/** Identifies the role a node plays in the cluster. */
public enum NodeType {
 
	/**
	 * This type of node includes {@link Caching} and {@link EventBus} tools
	 */
	EventBusApp("EventBusApp"),
	/**
	 * In addition to {@link NodeType#EventBusApp }, supports a self-hosting
	 * REST:API server
	 */
	RestAPIApp("RestAPIApp"),
	/**
	 * This type of node is Gateway for type of the {@link NodeType#RestAPIApp }
	 * nodes
	 */
	GatewayApp("GatewayApp"),
	/**
	 * This type of node is the WiLabs authentication and authersion node type
	 */
	AuthApp("AuthApp"),
	/**
	 * This type of node is Logging application
	 */
	LoggingApp("LoggingApp"),
	/**
	 * This type of node is the worker node type
	 */
	WorkerApp("WorkerApp"),
	/**
	 * This type of node is WiLabs management application.
	 */
	ManagementApp("ManagementApp"),
	/** Embedded MQTT broker hosted on the event bus runtime. */
	MqttBrokerApp("MqttBrokerApp"),
	/** OAuth 2.0 authorization server. */
	OAuthAuthorizationServerApp("OAuthAuthorizationServerApp");

	/** Shared lookup array. Treat its contents as read-only. */
	public static final NodeType[] VALUES = NodeType.values();

	/** Text label accepted by {@link #of(String)}. */
	public final String value;

	NodeType(String value) {
		this.value = value;
	}

	/**
	 * Looks up a node role by its label, ignoring case.
	 * @param value label to look up
	 * @return the matching node role
	 * @throws IllegalArgumentException if the label is null or unrecognized
	 */
	public static NodeType of(String value) {
		for (NodeType nodeType : VALUES) {
			if (nodeType.value.equalsIgnoreCase(value)) {
				return nodeType;
			}
		}
		throw new IllegalArgumentException("Could not find an appropriate NodeType for the value [" + value + "].");
	}

}