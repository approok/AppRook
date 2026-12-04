package com.approok.core.utils;

import com.approok.core.Context;
import com.approok.core.cluster.ClusterNode;

import java.util.List;
import java.util.Map.Entry;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * The Helper class for cluster node access
 * 
 * @author muharrem ugurelli
 *
 */
public class Nodes {

	/** Creates a helper for working with cluster node descriptors. */
	public Nodes() {
	}

	/**
	 * Get all nodes in the cluster
	 *
	 * @param context context for this operation
	 * @return the all nodes
	 */
	public static List<ClusterNode> getAllNodes(Context context) {

		return context.cluster().getNodes().entrySet().stream()
				.collect(Collectors.mapping(Entry::getValue, Collectors.toList())); 
	}

	/**
	 * Get the remote nodes
	 *
	 * @param context context for this operation
	 * @return the remote nodes
	 */
	public static List<ClusterNode> getRemoteNodes(Context context) {

		return context.cluster().getRemoteNodes();
	}



	/**
	 * Finds a cluster member by ID.
	 *
	 * @param context the context whose cluster to search
	 * @param nodeId the requested node ID
	 * @return the matching node, or {@code null} if no node matches
	 */
	public static ClusterNode getNodeById(Context context, String nodeId) {

		Optional<Entry<String, ClusterNode>> o = context.cluster().getNodes().entrySet().stream()
				.filter(p -> p.getValue().id().toString().equals(nodeId)).findAny();

		return o.isPresent() ? o.get().getValue() : null;

	}

	/**
	 * Finds a cluster member with the given attribute value.
	 *
	 * @param context the context whose cluster to search
	 * @param attributeName the attribute to match
	 * @param attributeValue the value to match
	 * @return the matching node, or {@code null} if no node matches
	 */
	public static ClusterNode getByAttr(Context context, String attributeName, String attributeValue) {

		Optional<Entry<String, ClusterNode>> o = context.cluster().getNodes().entrySet().stream()
				.filter(p -> p.getValue().attribute(attributeName).equals(attributeValue)).findAny();

		return o.isPresent() ? o.get().getValue() : null;
	}

	/**
	 * Returns collection of filter.
	 *
	 * @param context context for this operation
	 * @param predicate test that selects matching entries
	 * @return collection of filter
	 */
	public static List<Entry<String, ClusterNode>> filter(Context context,
			Predicate<? super Entry<String, ClusterNode>> predicate) {
		return context.cluster().getNodes().entrySet().stream().filter(predicate).collect(Collectors.toList());
	}

}
