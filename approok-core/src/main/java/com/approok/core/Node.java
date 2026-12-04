package com.approok.core;

import com.approok.cache.Caching;
import com.approok.core.eventbus.EventBus;
import com.approok.core.type.NodeType;

import java.io.Serializable;

/** Identifies an AppRook node and provides access to its runtime services. */
public interface Node extends Serializable {

	/**
	 * Gets globally unique node ID.
	 *
	 * Id is set when the node is starting and survives until the node is restarted
	 *
	 * @return Globally unique node ID.
	 */
	public String id();

	/**
	 * Get the Node name
	 * <p>
	 * The Name is the most basic classification attribute of the {@link Node}
	 *
	 *
	 * @return the name result
	 */
	public String name();

	/**
	 * Gets a node attribute.
	 * <p>
	 * Note that attributes cannot be changed at runtime.
	 * @param <T>  Attribute Type.
	 * @param name Attribute name. <b>Note</b> that attribute names starting with
	 * @return Attribute value or {@code null}.
	 */
	public <T> T attribute(String name);

	/**
	 * Gets the Type of Node
	 * <p>
	 * WiLabs supports 5 types of Node
	 * <ul>
	 * <li>{@link NodeType#EventBusApp } -> This type of node includes
	 * {@link Caching} and {@link EventBus} tools</li>
	 * <li>{@link NodeType#RestAPIApp } -> In addition to
	 * {@link NodeType#EventBusApp }, supports a self-hosting REST:API server</li>
	 * <li>{@link NodeType#GatewayApp } -> is the Gateway for type of the
	 * {@link NodeType#RestAPIApp } nodes</li>
	 * <li>{@link NodeType#AuthApp } -> is the WiLabs authentication and authersion
	 * node type</li>
	 * <li>{@link NodeType#LoggingApp } -> is the Logging application</li>
	 * <li>{@link NodeType#WorkerApp } -> is the worker node type</li>
	 * </ul>
	 *
	 * @return the cluster node type result
	 */
	public NodeType nodeType();
}
