package com.approok.core.cluster.discovery;

import java.util.List;
import java.util.Optional;

import com.approok.core.Node;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.eventbus.ConsumerRecord;

/**
 * Tracks the event bus topics served by cluster members. Implement this interface for a discovery
 * transport that supplies its own registry, and keep lookups consistent with consumer registration
 * and removal.
 *
 * @author muhar
 */
public interface EventBusRegistryService {

	/**
	 * Returns the subscriptions advertised to this registry.
	 *
	 * @return the advertised consumer records known to this registry
	 */
	default List<ConsumerRecord> subscriptions() {
		return List.of();
	}

	/**
	 * Reads up to the requested number of advertisements without materializing the registry.
	 * @param limit maximum number of records to return
	 * @return the sample, or empty when this registry cannot provide a bounded read
	 */
	default Optional<List<ConsumerRecord>> sampleSubscriptions(int limit) {
		return Optional.empty();
	}

	/**
	 * Register a consumer for the given topic for cluster nodes to access
	 *
	 * @param topic topic for this operation
	 * @param nodeId {@link Node#id()}
	 * @return consumer register id
	 */
	public String registerConsumer(String topic, String nodeId);

	/**
	 * Unregister consumer for the given topic on the given node
	 *
	 * @param topic topic for this operation
	 * @param nodeId {@link Node#id()}
	 * @return if consumer registration is found and removed
	 */
	public boolean unregisterConsumer(String topic, String nodeId);

	/**
	 * Unregister all consumer for the given node
	 * 
	 * @param nodeId the node whose registrations should be removed
	 * 
	 */
	public void unregisterConsumer(String nodeId);

	/**
	 * Gets available {@link ClusterNode}s for the given topic
	 *
	 * @param topic topic for this operation
	 * @return the available nodes
	 */
	public List<ClusterNode> getAvailableNodes(String topic);

	/**
	 * Select and gets {@link ClusterNode} for the given topic
	 *
	 * <p>
	 * Event Bus load balance operation must be processed in this methods
	 * implementation
	 *
	 * @param topic topic for this operation
	 * @return the select nodes result
	 */
	public ClusterNode selectNodes(String topic);

	/**
	 * Initialize the consumers for event bus registry operation
	 */
	public void initConsumers();

}
