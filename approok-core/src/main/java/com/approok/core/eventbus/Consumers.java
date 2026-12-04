package com.approok.core.eventbus;

import com.approok.core.async.Handler;

import java.util.Map.Entry;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/** Concurrent mapping from registered consumers to local message handlers. */
public class Consumers extends ConcurrentHashMap<Consumer, Handler<EventBusMessage>> {

	/** Creates an empty registry of topic consumers. */
	public Consumers() {
	}

	private static final long serialVersionUID = 1L;

	/**
	 * Returns the by topic.
	 *
	 * @param topic topic for this operation
	 * @return the by topic
	 */
	public Handler<EventBusMessage> getByTopic(String topic) {
		var registration = findByTopic(topic);
		return registration == null ? null : registration.getValue();
	}

	Entry<Consumer, Handler<EventBusMessage>> findByTopic(String topic) {
		return entrySet().stream().filter(entry -> Objects.equals(entry.getKey().getTopic(), topic))
				.findFirst().orElse(null);
	}

	/**
	 * Returns whether the operation succeeded.
	 *
	 * @param topic topic for this operation
	 * @return whether the operation succeeded
	 */
	public boolean containTopic(String topic) {
		return entrySet().stream().anyMatch(p -> p.getKey().getTopic().equals(topic));
	}
	
	/**
	 * Removes the matching by topic from this consumers.
	 *
	 * @param topic topic for this operation
	 * @return whether the operation succeeded
	 */
	public boolean removeByTopic(String topic) {
		return entrySet().removeIf(p-> p.getKey().getTopic().equals(topic));
	}
}
