package com.approok.core.cluster;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.approok.core.Node;
import com.approok.core.json.JsonObject;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.socket.AbstractNetworkSocket;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.SocketAddressImpl;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.core.type.ConnectionSide;
import com.approok.core.type.NodeType;

import io.netty.channel.DefaultChannelId;

import java.util.Collection;
import java.util.Map;

/**
 * {@link Node} implementation for {@link Cluster}
 * 
 * @author muharrem ugurelli
 *
 */
public class ClusterNode implements Node {

	/** Creates an empty node descriptor for later population. */
	public ClusterNode() {
	}

	private static final long serialVersionUID = 1L;

	/** Identifier. */
	private String id;
	/** Name. */
	private String name;
	/** Cluster name. */
	private String clusterName;
	/** Stable identity used for cache replication. */
	private String cacheReplicationIdentity;

	/** {@return the stable identity used for cache replication} */
	public String getCacheReplicationIdentity() { return cacheReplicationIdentity; }
	/**
	 * Sets the stable identity used for cache replication.
	 *
	 * @param identity new stable identity used for cache replication
	 */
	public void setCacheReplicationIdentity(String identity) { cacheReplicationIdentity = identity; }
	/** Attributes. */
	private Map<String, Object> attributes;
	/** Connection side. */
	private ConnectionSide connectionSide;
	/** Advertised discovery address. */
	private SocketAddress discoveryAddress;
	/** Advertised cluster communication address. */
	private SocketAddress comAddress;
	/** Addresses. */
	private Collection<String> addresses;
	/** Cluster join timestamp in epoch milliseconds. */
	private long joinTime;
	/** Scale. */
	private int scale = 1;
	/** Server-side channel for local communication. */
	@JsonIgnore
	private AbstractNetworkSocket<AbstractInteractMessage> comServerLocalSocket;
	/** Identifier of the peer's communication channel. */
	private DefaultChannelId remoteComsocketId;

	/** Cluster node type. */
	protected NodeType nodeType;

	/**
	 * Pre-parsed endpoint configuration derived from the {@code "endPointConfiguration"}
	 * attribute string. Populated once in {@link #fromJson} and in {@link #setAttributes}
	 * so callers never need to call {@code new JsonObject(attribute(...).toString())} on
	 * every request.
	 * <p>
	 * {@code null} when the node has no HTTP endpoint
	 * (i.e. {@code "hasHttpEndPoint"} attribute is {@code false}).
	 */
	@JsonIgnore
	private JsonObject parsedEndPointConfig;

	/** Discovery socket. */
	@JsonIgnore
	private volatile TCPMessageSocket discoverySocket;

	/** Cluster communication socket. */
	@JsonIgnore
	private volatile TCPMessageSocket comSocket;

	/** Flag used while replacing the communication socket. */
	public boolean comSocketLock = false;

	/**
	 * {@return the node identifier used to route cluster operations}
	 */
	public String id() {
		return id;
	}

	/**
	 * Encodes the node descriptor for exchange with other nodes.
	 *
	 * @return node descriptor in JSON form
	 */
	public JsonObject toJson() {
		JsonObject result = new JsonObject();
		result.put("id", id());
		result.put("clusterName", clusterName);
		result.put("cacheReplicationIdentity", cacheReplicationIdentity);
		result.put("name", getName());
		result.put("attributes", attributes);
		result.put("connectionSide", connectionSide);
		result.put("discoveryAddress", discoveryAddress);
		result.put("comAddress", comAddress);
		result.put("addresses", addresses);
		result.put("joinTime", joinTime);
		result.put("nodeType", nodeType);
		// result.put("remoteComsocketId", remoteComsocketId);
		return result;
	}

	/**
	 * Creates a local descriptor from the advertised node properties.
	 *
	 * @param json JSON object containing the input fields
	 * @return decoded node descriptor
	 */
	public static ClusterNode fromJson(JsonObject json) {
		ClusterNode clusterNode = new ClusterNode();

		if (json.getJsonObject("comAddress") != null) {
			SocketAddress comAddress = SocketAddressImpl.fromJson(json.getJsonObject("comAddress"));
			clusterNode.setComAddress(comAddress);
		}

		clusterNode.setClusterName(json.getString("clusterName"));
		clusterNode.setCacheReplicationIdentity(json.getString("cacheReplicationIdentity"));
		clusterNode.setId(json.getString("id"));
		clusterNode.setJoinTime(json.getLong("joinTime"));
		clusterNode.setName(json.getString("name"));
		clusterNode.setNodeType(NodeType.valueOf(json.getString("nodeType")));
		SocketAddress discAddress = json.getJsonObject("discAddress") != null
				? SocketAddressImpl.fromJson(json.getJsonObject("discAddress"))
				: null;
		clusterNode.setDiscoveryAddress(discAddress);
		clusterNode.setAddresses(json.getJsonArray("addresses").getList(String.class));
		clusterNode.setAttributes(json.getJsonObject("attributes").toMap());

		return clusterNode;

	}

	@Override
	public String toString() {
		return "[ id=" + id() + ", name=" + getName() + ", nodeType=" + nodeType() + ", comAddress="
				+ getComAddress().toString()
				+ (getDiscoveryAddress() != null ? ", discoveryAddress=" + getDiscoveryAddress().toString() : "")
				+ ", dscSide=" + connectionSide + " ]";
	}

	@Override
	public boolean equals(Object obj) {
		if (obj instanceof ClusterNode o) {
			return o.id().equals(this.id());
		}
		return false;
	}

	/**
	 * Sets the identifier.
	 *
	 * @param id identifier
	 */
	public void setId(String id) {
		this.id = id;
	}

	/** {@return the name} */
	public String getName() {
		return name;
	}

	/**
	 * Sets the name.
	 *
	 * @param name name
	 */
	public void setName(String name) {
		this.name = name;
	}

	/**
	 * Sets the cluster node type.
	 *
	 * @param nodeType new cluster node type
	 */
	public void setNodeType(NodeType nodeType) {
		this.nodeType = nodeType;
	}

	/** {@return the connection side} */
	public ConnectionSide getConnectionSide() {
		return connectionSide;
	}

	/**
	 * Sets the connection side.
	 *
	 * @param connectionSide new connection side
	 */
	public void setConnectionSide(ConnectionSide connectionSide) {
		this.connectionSide = connectionSide;
	}

	/** {@return the advertised cluster communication address} */
	public SocketAddress getComAddress() {
		return comAddress;
	}

	/** {@return the advertised discovery address} */
	public SocketAddress getDiscoveryAddress() {

		return discoveryAddress;
	}

	/** {@return the cluster communication socket} */
	public TCPMessageSocket getComSocket() {
		return comSocket;
	}

	/**
	 * Sets the cluster communication socket.
	 *
	 * @param comSocket new cluster communication socket
	 */
	public void setComSocket(TCPMessageSocket comSocket) {
		if (comSocket != null) comSocket.observeClusterPeer(id());
		this.comSocket = comSocket;
	}

	/**
	 * Sets the discovery socket.
	 *
	 * @param discoverySocket new discovery socket
	 */
	public void setDiscoverySocket(TCPMessageSocket discoverySocket) {
		this.discoverySocket = discoverySocket;
	}

	/** {@return the discovery socket} */
	public TCPMessageSocket getDiscoverySocket() {
		return discoverySocket;
	}

	/**
	 * Sets the advertised discovery address.
	 *
	 * @param discoveryAddress new advertised discovery address
	 */
	public void setDiscoveryAddress(SocketAddress discoveryAddress) {
		this.discoveryAddress = discoveryAddress;
	}

	/**
	 * Sets the advertised cluster communication address.
	 *
	 * @param comAddress new advertised cluster communication address
	 */
	public void setComAddress(SocketAddress comAddress) {
		this.comAddress = comAddress;
	}

	/**
	 * Get the time in milliseconds the node joins the cluster
	 *
	 * @return the cluster join timestamp in epoch milliseconds
	 */
	public long getJoinTime() {
		return joinTime;
	}

	/**
	 * Set the time in milliseconds the node joins the cluster
	 * <p>
	 * Automatically set to <code>System.currentTimeMillis()</code>
	 *
	 * @param joinTime new cluster join timestamp in epoch milliseconds
	 */
	public void setJoinTime(long joinTime) {
		this.joinTime = joinTime;
	}

	/**
	 * Returns the map of node attributes advertised to peers.
	 *
	 * @return All node attributes.
	 */
	public Map<String, Object> getAttributes() {
		return attributes;
	}

	/**
	 * Assigns the node's attributes and updates the cached endpoint configuration.
	 *
	 * @param attributes attribute map to use as the local descriptor
	 */
	public void setAttributes(Map<String, Object> attributes) {
		this.attributes = attributes;
		this.parsedEndPointConfig = parseEndPointConfig(attributes);
	}

	/**
	 * Returns the pre-parsed {@code endPointConfiguration} as a {@link JsonObject},
	 * or {@code null} if the node has no HTTP endpoint.
	 *
	 * @return parsed HTTP endpoint configuration, or {@code null} if absent
	 */
	public JsonObject getParsedEndPointConfig() {
		return parsedEndPointConfig;
	}

	/**
	 * Directly sets the pre-parsed endpoint configuration.
	 * <p>
	 * Used by {@code AbstractWebApplication.initAttributes()} for the local node,
	 * where the {@link JsonObject} is already available without re-parsing.
	 * Remote nodes go through {@link #setAttributes(Map)} which calls
	 * {@link #parseEndPointConfig(Map)} internally.
	 *
	 * @param parsedEndPointConfig parsed endpoint config, may be {@code null}
	 */
	public void setParsedEndPointConfig(JsonObject parsedEndPointConfig) {
		this.parsedEndPointConfig = parsedEndPointConfig;
	}

	private static JsonObject parseEndPointConfig(Map<String, Object> attributes) {
		if (attributes == null) return null;
		try {
			Object raw = attributes.get("endPointConfiguration");
			if (raw == null) return null;
			return new JsonObject(raw.toString());
		} catch (Exception e) {
			return null;
		}
	}

	/**
	 * Get an attribute with the given name
	 */
	@SuppressWarnings("unchecked")
	@Override
	public <T> T attribute(String name) {
		return (T) getAttributes().get(name);
	}

	/** {@return the addresses} */
	public Collection<String> addresses() {
		return addresses;
	}

	/**
	 * Sets the addresses.
	 *
	 * @param addresses new addresses
	 */
	public void setAddresses(Collection<String> addresses) {
		this.addresses = addresses;
	}

	@Override
	public String name() {
		return name;
	}

	@Override
	public NodeType nodeType() {
		return nodeType;
	}

	/** {@return the cluster name} */
	public String getClusterName() {
		return clusterName;
	}

	/**
	 * Sets the cluster name.
	 *
	 * @param clusterName cluster name
	 */
	public void setClusterName(String clusterName) {
		this.clusterName = clusterName;
	}

	/** {@return the scale} */
	public int getScale() {
		return scale;
	}

	/**
	 * Sets the scale.
	 *
	 * @param scale new scale
	 */
	public void setScale(int scale) {
		this.scale = scale;
	}

	/** {@return the server-side channel for local communication} */
	public AbstractNetworkSocket<AbstractInteractMessage> getComServerLocalSocket() {
		return comServerLocalSocket;
	}

	/**
	 * Sets the server-side channel for local communication.
	 *
	 * @param comServerLocalSocket server-side channel for local communication
	 */
	public void setComServerLocalSocket(AbstractNetworkSocket<AbstractInteractMessage> comServerLocalSocket) {
		this.comServerLocalSocket = comServerLocalSocket;
	}

	/** {@return the identifier of the peer's communication channel} */
	public DefaultChannelId getRemoteComsocketId() {
		return remoteComsocketId;
	}

	/**
	 * Sets the identifier of the peer's communication channel.
	 *
	 * @param remoteComsocketId identifier of the peer's communication channel
	 */
	public void setRemoteComsocketId(DefaultChannelId remoteComsocketId) {
		this.remoteComsocketId = remoteComsocketId;
	}

}
