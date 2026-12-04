package com.approok.core.eventbus;

import java.io.Serializable;

/** Configuration and metadata for an event bus consumer. */
public class EventBusConsumer implements Serializable {

	/** Creates an event bus consumer before its topic and handler are assigned. */
	public EventBusConsumer() {
	}

	private static final long serialVersionUID = 2331296982558043821L;
	/** Node identifier. */
	private String nodeId;
	/** Topic. */
	private String topic;
	/** Service name. */
	private String serviceName;

	/**
	 * Creates an event bus consumer from the supplied input.
	 *
	 * @param topic topic for this operation
	 * @param nodeId node identifier
	 * @return the resulting event bus consumer
	 */
	public static EventBusConsumer create(String topic, String nodeId) {
		EventBusConsumer eventBusConsumer = new EventBusConsumer();
		eventBusConsumer.setTopic(topic);
		eventBusConsumer.setNodeId(nodeId);
		return eventBusConsumer;
	}

	/**
	 * Creates an event bus consumer from the supplied input.
	 *
	 * @param topic topic for this operation
	 * @param nodeId node identifier
	 * @param serviceName service name for this operation
	 * @return the resulting event bus consumer
	 */
	public static EventBusConsumer create(String topic, String nodeId, String serviceName) {
		EventBusConsumer eventBusConsumer = new EventBusConsumer();
		eventBusConsumer.setTopic(topic);
		eventBusConsumer.setNodeId(nodeId);
		eventBusConsumer.setServiceName(serviceName);
		return eventBusConsumer;
	}

	/** {@return the node identifier} */
	public String getNodeId() {
		return nodeId;
	}

	/**
	 * Sets the node identifier.
	 *
	 * @param nodeId node identifier
	 */
	public void setNodeId(String nodeId) {
		this.nodeId = nodeId;
	}

	/** {@return the topic} */
	public String getTopic() {
		return topic;
	}

	/**
	 * Sets the topic.
	 *
	 * @param topic new topic
	 */
	public void setTopic(String topic) {
		this.topic = topic;
	}

	/** {@return the service name} */
	public String getServiceName() {
		return serviceName;
	}

	/**
	 * Sets the service name.
	 *
	 * @param serviceName new service name
	 */
	public void setServiceName(String serviceName) {
		this.serviceName = serviceName;
	}

}
