package com.approok.core.eventbus;

import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.security.AccessEntries;
import com.approok.core.security.AccessEntryValue;
import com.approok.core.type.QueueCapacityMode;

import java.io.Serializable;
import java.util.Set;



/**
 * The configuration class for the {@link EventBus}
 * 
 * @author muharrem ugurelli
 *
 */
public class EventBusConfig implements Serializable {

	/** Creates an event bus configuration with its default settings. */
	public EventBusConfig() {
	}

	private static final long serialVersionUID = 4828353598653503891L;

	/** Default request queue size. */
	private final int DEFAULT_REQUEST_QUEUE_SIZE = 100;

	/** Default event bus timeout. */
	private final int DEFAULT_EVENTBUS_TIMEOUT= 60 * 1000;

	/** Default explore timeout. */
	private final int DEFAULT_EXPLORE_TIMEOUT = 10 * 1000;

	/**
	 * The response timeout in milliseconds
	 */
	private int timeout = DEFAULT_EVENTBUS_TIMEOUT;

	/**
	 * The consumer discovery/explore timeout in milliseconds
	 * <p>
	 * Bounds target-node resolution (discovery lookup and per-node consumer
	 * explore) before the actual request is sent. A stale node must not stall
	 * every request for the full response {@link #timeout}
	 */
	private int exploreTimeout = DEFAULT_EXPLORE_TIMEOUT;

	/**
	 * AccessEntries for the local consumer permissions
	 */
	private AccessEntries accessEntry;

	/** Quiet unhandled denied topics. */
	private Set<String> quietUnhandledDeniedTopics = Set.of();

	/**
	 * The maximum queueSize for EventBus request
	 */
	private int requestQueueSize = DEFAULT_REQUEST_QUEUE_SIZE;

	/** Policy applied when the queue is full. */
	private QueueCapacityMode queueSizeMode = QueueCapacityMode.ACCEPT_NEW;

	/**
	 * Creates an event bus configuration from the supplied input.
	 *
	 * @param jsonObject JSON object containing the input fields
	 * @return the resulting event bus configuration
	 */
	public static EventBusConfig of(JsonObject jsonObject) {
		EventBusConfig eventBusConfiguration = Json.decodeValue(jsonObject.encode(), EventBusConfig.class);
		return eventBusConfiguration;
	}

	/**
	 * Default event bus configuration
	 *
	 * @return the resulting event bus configuration
	 */
	public static EventBusConfig defaultConfig() {
		EventBusConfig config = new EventBusConfig();
		AccessEntries ae = new AccessEntries();
		ae.add(AccessEntryValue.any());
		config.withAccessEntry(ae);
		return config;
	}

	/**
	 * Use this method to set which nodes can access the consumers of the local node
	 *
	 * <p>
	 * If the Access Entries doesn't set when service initializing, all the other
	 * Nodes in the cluster can the consumers of the local node
	 *
	 * @param accessEntry the access rules for event bus operations
	 * @return this event bus configuration
	 */
	public EventBusConfig withAccessEntry(AccessEntries accessEntry) {
		this.accessEntry = accessEntry;
		return this;
	}

	/**
	 * Gets which nodes can access the consumers of the local node
	 *
	 * <p>
	 * If the Access Entries doesn't set when service initializing, all the other
	 * Nodes in the cluster can the consumers of the local node
	 *
	 * @return the access entry
	 */
	public AccessEntries getAccessEntry() {
		return accessEntry;
	}

	/**
	 * Topics whose denied messages skip the console diagnostic when there is no local consumer.
	 *
	 * @return the quiet unhandled denied topics
	 */
	public Set<String> getQuietUnhandledDeniedTopics() {
		return quietUnhandledDeniedTopics == null ? Set.of() : quietUnhandledDeniedTopics;
	}

	/**
	 * Sets the quiet unhandled denied topics.
	 *
	 * @param topics new quiet unhandled denied topics
	 */
	public void setQuietUnhandledDeniedTopics(Set<String> topics) {
		quietUnhandledDeniedTopics = topics == null ? Set.of() : Set.copyOf(topics);
	}

	/**
	 * Get the maximum Request QueueSize
	 *
	 * @return the request queue size
	 */
	public int getRequestQueueSize() {
		return requestQueueSize;
	}

	/**
	 * Set the maximum Request QueueSize
	 *
	 * @param requestQueueSize new request queue size
	 */
	public void setRequestQueueSize(int requestQueueSize) {
		this.requestQueueSize = requestQueueSize;
	}

	/** {@return the policy applied when the queue is full} */
	public QueueCapacityMode getQueueSizeMode() {
		return queueSizeMode;
	}

	/**
	 * Sets the policy applied when the queue is full.
	 *
	 * @param queueSizeMode policy applied when the queue is full
	 */
	public void setQueueSizeMode(QueueCapacityMode queueSizeMode) {
		this.queueSizeMode = queueSizeMode;
	}

	/**
	 * Gets the response timeout in milliseconds, including the wait for the first local reply.
	 *
	 * @return the timeout
	 */
	public int getTimeout() {
		return timeout;
	}

	/**
	 * Sets the response timeout in milliseconds, including the wait for the first local reply.
	 *
	 * @param timeout new timeout
	 */
	public void setTimeout(int timeout) {
		this.timeout = timeout;
	}

	/**
	 * Gets the consumer discovery/explore timeout
	 *
	 * @return the explore timeout
	 */
	public int getExploreTimeout() {
		return exploreTimeout;
	}

	/**
	 * Sets the consumer discovery/explore timeout
	 *
	 * @param exploreTimeout new explore timeout
	 */
	public void setExploreTimeout(int exploreTimeout) {
		this.exploreTimeout = exploreTimeout;
	}

}
