package com.approok.core.security;

import com.approok.core.type.AccessEntryType;

import java.io.Serializable;

/**
 * One serializable access criterion. Prefer the named factories to set the discriminant
 * and its corresponding field together. For deserialization, set both explicitly.
 */
public class AccessEntryValue implements Serializable {

	/**
	 * 
	 */
	private static final long serialVersionUID = 1L;

	/** Access entry type. */
	private AccessEntryType accessEntryType;

	/** Sub net. */
	private String subNet;
	/** Host. */
	private String host;
	/** Node name. */
	private String nodeName;

	/**
	 * Stores the supplied criterion values. A non-null node name takes precedence, then
	 * host, then subnet. All-null inputs leave the criterion kind unset.
	 * @param subNet subnet value, possibly null
	 * @param host host value, possibly null
	 * @param nodeName node name, possibly null
	 */
	public AccessEntryValue(String subNet, String host, String nodeName) {
		this.host = host;
		this.subNet = subNet;
		this.nodeName = nodeName;

		this.accessEntryType = subNet != null ? AccessEntryType.SUBNET : this.accessEntryType;

		this.accessEntryType = host != null ? AccessEntryType.HOST : this.accessEntryType;

		this.accessEntryType = nodeName != null ? AccessEntryType.NODE_NAME : this.accessEntryType;

	}

	/** Creates an access entry value with default field values. */
	public AccessEntryValue() {
	}

	/** {@return the any result} */
	public static AccessEntryValue any() {
		AccessEntryValue accessEntryValue = new AccessEntryValue();
		accessEntryValue.accessEntryType = AccessEntryType.ANY;
		return accessEntryValue;
	}

	/**
	 * Returns the sub net result.
	 *
	 * @param subNet sub net for this operation
	 * @return the sub net result
	 */
	public static AccessEntryValue subNet(String subNet) {
		AccessEntryValue accessEntryValue = new AccessEntryValue();
		accessEntryValue.accessEntryType = AccessEntryType.SUBNET;
		accessEntryValue.subNet = subNet;
		return accessEntryValue;
	}

	/**
	 * Returns the host result.
	 *
	 * @param host host for this operation
	 * @return the host result
	 */
	public static AccessEntryValue host(String host) {
		AccessEntryValue accessEntryValue = new AccessEntryValue();
		accessEntryValue.accessEntryType = AccessEntryType.HOST;
		accessEntryValue.host = host;
		return accessEntryValue;
	}

	/**
	 * Returns the node name result.
	 *
	 * @param nodeName node name for this operation
	 * @return the node name result
	 */
	public static AccessEntryValue nodeName(String nodeName) {
		AccessEntryValue accessEntryValue = new AccessEntryValue();
		accessEntryValue.accessEntryType = AccessEntryType.NODE_NAME;
		accessEntryValue.nodeName = nodeName;
		return accessEntryValue;
	}

	/** {@return the access entry type} */
	public AccessEntryType getAccessEntryType() {
		return accessEntryType;
	}

	/**
	 * Sets the access entry type.
	 *
	 * @param accessEntryType new access entry type
	 */
	public void setAccessEntryType(AccessEntryType accessEntryType) {
		this.accessEntryType = accessEntryType;
	}

	/** {@return the host} */
	public String getHost() {
		return host;
	}

	/**
	 * Sets the host.
	 *
	 * @param host new host
	 */
	public void setHost(String host) {
		this.host = host;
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

	/** {@return the sub net} */
	public String getSubNet() {
		return subNet;
	}

	/**
	 * Sets the sub net.
	 *
	 * @param subNet new sub net
	 */
	public void setSubNet(String subNet) {
		this.subNet = subNet;
	}

}
