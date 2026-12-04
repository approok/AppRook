package com.approok.cache;

import com.approok.core.cluster.ClusterNode;
import com.approok.core.type.NodeType;

import java.io.Serializable;

/** Identifies the group of nodes associated with a cache. */
public class CacheGroup implements Serializable {

	/** Creates a group with no node or attribute filters selected. */
	public CacheGroup() {
	}

	private static final long serialVersionUID = 2500732677294752784L;
	/** Node name. */
	private String nodeName;
	/** Cluster node type. */
	private NodeType nodeType;
	/** Att name. */
	private String attName;
	/** Att value. */
	private String attValue;

	/**
	 * The cache is grouped only for nodes whose node name is equal to the given
	 * nodeName
	 *
	 * @param nodeName {@link ClusterNode #getName()}
	 * @return the node name result
	 */
	public static CacheGroup nodeName(String nodeName) {
		CacheGroup cacheGroup = new CacheGroup();
		cacheGroup.setNodeName(nodeName);
		return cacheGroup;
	}

	/**
	 * The cache is grouped only for nodes whose node type is equal to the given
	 * {@link NodeType}
	 *
	 * @param nodeType the node role to match
	 * @return the cluster node type result
	 */
	public static CacheGroup nodeType(NodeType nodeType) {
		CacheGroup cacheGroup = new CacheGroup();
		cacheGroup.setNodeType(nodeType);
		return cacheGroup;
	}

	/**
	 * The cache is grouped only for nodes whose attributes have the given attribute
	 *
	 * @param attName {@link ClusterNode #getAttributes()}
	 * @param attval  {@link ClusterNode #getAttributes()}
	 * @return the attribute result
	 */
	public static CacheGroup attribute(String attName, String attval) {
		CacheGroup cacheGroup = new CacheGroup();
		cacheGroup.setAttName(attName);
		cacheGroup.setAttValue(attval);
		return cacheGroup;
	}

	/** {@return the node name} */
	public String getNodeName() {
		return nodeName;
	}

	/**
	 * Sets the node name.
	 *
	 * @param nodeName new node name
	 */
	public void setNodeName(String nodeName) {
		this.nodeName = nodeName;
	}

	/** {@return the cluster node type} */
	public NodeType getNodeType() {
		return nodeType;
	}

	/**
	 * Sets the cluster node type.
	 *
	 * @param nodeType new cluster node type
	 */
	public void setNodeType(NodeType nodeType) {
		this.nodeType = nodeType;
	}

	/** {@return the att name} */
	public String getAttName() {
		return attName;
	}

	/**
	 * Sets the att name.
	 *
	 * @param attName new att name
	 */
	public void setAttName(String attName) {
		this.attName = attName;
	}

	/** {@return the att value} */
	public String getAttValue() {
		return attValue;
	}

	/**
	 * Sets the att value.
	 *
	 * @param attValue new att value
	 */
	public void setAttValue(String attValue) {
		this.attValue = attValue;
	}

}
