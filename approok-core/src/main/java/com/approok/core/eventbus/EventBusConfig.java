package com.approok.core.eventbus;

import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.security.AccessEntries;
import com.approok.core.security.AccessEntryValue;
import com.approok.core.type.QueueCapacityMode;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;

import java.io.Serializable;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;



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

	/** Exact session request address and certificate identities, independent of ordinary access entries. */
	public record SessionValidation(String topic, String authMemberUri, List<String> restMemberUris)
			implements Serializable {
		public SessionValidation {
			if (topic == null || topic.isBlank() || !topic.equals(topic.strip()) || topic.contains("*")
					|| authMemberUri == null || restMemberUris == null || restMemberUris.size() != 2) {
				throw new IllegalArgumentException("Invalid session validation settings");
			}
			restMemberUris = List.copyOf(restMemberUris);
			var identities = Set.of(authMemberUri, restMemberUris.get(0), restMemberUris.get(1));
			String prefix = "urn:approok:cluster:";
			int marker = authMemberUri.lastIndexOf(":member:");
			if (!authMemberUri.startsWith(prefix) || marker <= prefix.length()) {
				throw new IllegalArgumentException("Missing session validation cluster");
			}
			String memberPrefix = authMemberUri.substring(0, marker + ":member:".length());
			for (String uri : identities) {
				if (!uri.startsWith(memberPrefix) || uri.contains("*") || !java.net.URI.create(uri).isAbsolute()) {
					throw new IllegalArgumentException("Invalid session validation member URI");
				}
				String suffix = uri.substring(memberPrefix.length());
				if (!UUID.fromString(suffix).toString().equals(suffix)) {
					throw new IllegalArgumentException("Non-canonical session validation member URI");
				}
			}
		}
	}

	private volatile SessionValidation sessionValidation;
	private transient boolean sessionPolicyBound;

	/** Only the validation policy is fixed when this configuration is installed. */
	synchronized SessionValidation bindSessionPolicy(SessionValidation expected) {
		if (!java.util.Objects.equals(sessionValidation, expected)) {
			throw new IllegalArgumentException("Session validation settings cannot change on a running EventBus");
		}
		sessionPolicyBound = true;
		return sessionValidation;
	}

	/** An absent block keeps the existing EventBus policy. An explicit null is invalid. */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public SessionValidation getSessionValidation() {
		return sessionValidation;
	}

	/** Read strict input types without coercing JSON scalars to topic or identity strings. */
	@JsonSetter(value = "sessionValidation", nulls = Nulls.FAIL)
	public synchronized void setSessionValidation(Map<String, Object> settings) {
		if (settings == null || settings.size() != 3 || !(settings.get("topic") instanceof String topic)
				|| !(settings.get("authMemberUri") instanceof String auth)
				|| !(settings.get("restMemberUris") instanceof List<?> rest) || rest.size() != 2
				|| !(rest.get(0) instanceof String first) || !(rest.get(1) instanceof String second)) {
			throw new IllegalArgumentException("Expected a session validation topic, Auth URI and two REST URIs");
		}
		var requested = new SessionValidation(topic, auth, List.of(first, second));
		if (sessionPolicyBound) {
			bindSessionPolicy(requested);
			return;
		}
		sessionValidation = requested;
	}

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
