package com.approok.core.eventbus;

import java.util.Objects;

/**
 * Identifies a node's subscription to a topic.
 * @param topic non-null subscribed address
 * @param nodeId non-null owner identifier
 */
public record ConsumerRecord(String topic, String nodeId) {

	/**
	 * Creates the subscription key.
	 * @throws NullPointerException if the topic or node ID is null
	 */
	public ConsumerRecord {
		Objects.requireNonNull(topic);
		Objects.requireNonNull(nodeId);
	}

}
