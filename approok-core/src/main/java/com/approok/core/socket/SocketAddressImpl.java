package com.approok.core.socket;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonTypeName;
import com.approok.core.Arguments;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import io.netty.util.NetUtil;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.Objects;

/**
 * A socket address implementation
 * 
 * @author muharrem ugurelli
 *
 */
@JsonTypeName("SocketAddressImpl")
public class SocketAddressImpl implements SocketAddress {
	private static final long serialVersionUID = 6684434741129764472L;

	/** Host. */
	@JsonProperty(value = "host")
	private String host;
	/** Host name. */
	private String hostName;
	/** IP address. */
	private InetAddress ipAddress;
	/** Port. */
	private int port;
	/** Textual range of ports. */
	@JsonProperty(value = "portRange")
	private String portRange;
	/** Path. */
	@JsonProperty(value = "path")
	private String path;

	/** Creates a socket address with default field values. */
	public SocketAddressImpl() {
	}

	/**
	 * Creates a socket address with the supplied address.
	 *
	 * @param address address for this operation
	 */
	public SocketAddressImpl(InetSocketAddress address) {
		Arguments.range(address.getPort(), 0, 65535, "port must be in range 0 <= p <= 65535");
		this.path = null;
		this.port = address.getPort();
		this.host = address.getHostString();
		if (address.isUnresolved()) {
			this.hostName = address.getHostName();
			this.ipAddress = null;
		} else {
			String host = address.getHostString();
			if (NetUtil.isValidIpV4Address(host) || NetUtil.isValidIpV6Address(host)) {
				host = null;
			}
			this.hostName = host;
			this.ipAddress = address.getAddress();
		}

	}

	/**
	 * Creates a socket address with the supplied port and host.
	 *
	 * @param port port for this operation
	 * @param host host for this operation
	 */
	public SocketAddressImpl(int port, String host) {

		try {
			Arguments.range(port, 0, 65535, "port must be in range 0 <= p <= 65535");
			this.path = null;
			this.port = port;
			if (NetUtil.isValidIpV4Address(host)) {
				InetAddress ip;
				try {
					ip = InetAddress.getByAddress(NetUtil.createByteArrayFromIpAddressString(host));
				} catch (UnknownHostException e) {
					throw new RuntimeException(e);
				}
				this.host = host;
				this.hostName = null;
				this.ipAddress = ip;
			} else if (NetUtil.isValidIpV6Address(host)) {
				Inet6Address ip = NetUtil.getByName(host);
				this.host = host;
				this.hostName = null;
				this.ipAddress = ip;
			} else {
				Arguments.check(!host.isEmpty(), "host name must not be empty");
				this.host = host;
				this.hostName = host;
				this.ipAddress = null;
			}
		} catch (Exception e) {
			e.printStackTrace();
		}

	}

	/**
	 * Creates a socket address with the supplied path.
	 *
	 * @param path filesystem or resource path to use
	 */
	public SocketAddressImpl(String path) {
		Objects.requireNonNull(path, "domain socket path must be non null");
		Arguments.check(!path.isEmpty(), "domain socket must not be empty");
		this.port = -1;
		this.host = null;
		this.ipAddress = null;
		this.hostName = null;
		this.path = path;
	}

	@Override
	public JsonObject toJson() {
		return new JsonObject(Json.encode(this));
	}

	/**
	 * Create from {@link JsonObject}
	 *
	 * @param json JSON object containing the input fields
	 * @return the resulting socket address impl
	 */
	public static SocketAddressImpl fromJson(JsonObject json) {

		String host = json.getString("hostName", json.getString("host"));
		SocketAddressImpl addressImpl = new SocketAddressImpl(json.getInteger("port"), host);
		addressImpl.hostName = host;
		addressImpl.path = json.getString("path") == null ? null : json.getString("path");
		return addressImpl;
	}

	@Override
	public String toString() {
		return "[" + host + ":" + port + "]";
	}

	@Override
	public String path() {
		return path;
	}

	/** {@return the path} */
	public String getPath() {
		return path;
	}

	@Override
	public String host() {
		return host;
	}

	@Override
	public String hostName() {
		return hostName;
	}

	/** {@return the host name} */
	public String getHostName() {
		return hostName;
	}

	@Override
	public String hostAddress() {
		return ipAddress == null ? null : ipAddress.getHostAddress();
	}

	/** {@return the host address} */
	@JsonIgnore
	public String getHostAddress() {
		return hostAddress();
	}

	@Override
	public int port() {
		return port;
	}

	/** {@return the port} */
	public int getPort() {
		return port();
	}

	@Override
	public boolean isInetSocket() {
		return path == null;
	}

	@Override
	public boolean isDomainSocket() {
		return path != null;
	}

	/** {@return the IP address} */
	public InetAddress ipAddress() {
		return ipAddress;
	}

	@Override
	public boolean equals(Object o) {
		if (this == o)
			return true;
		if (o == null || getClass() != o.getClass())
			return false;

		SocketAddressImpl that = (SocketAddressImpl) o;
		return port == that.port && Objects.equals(host, that.host) && Objects.equals(path, that.path);
	}

	@Override
	public int hashCode() {
		int result = Objects.hashCode(host) + Objects.hashCode(port);
		return result;
	}

	@Override
	public String portRange() {
		return portRange;
	}


}
