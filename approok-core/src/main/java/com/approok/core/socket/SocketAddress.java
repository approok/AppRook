package com.approok.core.socket;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.approok.core.json.JsonObject;

import java.io.Serializable;
import java.net.InetSocketAddress;

/**
 * Describes an internet endpoint or a local domain socket path. Use the appropriate
 * factory for the transport and check {@link #isInetSocket()} before converting to
 * an {@link InetSocketAddress}.
 */
@JsonDeserialize(as = SocketAddressImpl.class)
public interface SocketAddress extends Serializable {

	/**
	 * Constructs an internet address from a name or IP literal. A host name is retained for
	 * later resolution. Supply inputs in range because the implementation logs construction
	 * errors and can return a partially initialized address.
	 * @param port port from zero through 65535
	 * @param host nonempty hostname or IP literal
	 * @return the address descriptor
	 */
	static SocketAddress inetSocketAddress(int port, String host) {
		return new SocketAddressImpl(port, host);
	}

	/**
	 * Create a domain socket address from a {@code path}.
	 *
	 * @param path the address path
	 * @return the created socket address
	 */
	static SocketAddress domainSocketAddress(String path) {
		return new SocketAddressImpl(path);
	}

	/**
	 * Create a inet socket address from a Java {@link InetSocketAddress}. <br/>
	 * No name resolution will be attempted.
	 *
	 * @param address the address
	 * @return the created socket address
	 */
	static SocketAddress inetSocketAddress(InetSocketAddress address) {
		return new SocketAddressImpl(address);
	}

	/**
	 * Encodes the fields of this socket address as a JSON object.
	 *
	 * @return JSON object containing the serialized fields
	 */
	public JsonObject toJson();

	/**
	 * Creates a Java internet address, which can resolve the hostname.
	 * @return the converted address
	 */
	default InetSocketAddress asInetSocketAddress() {
		return new InetSocketAddress(host(), port());
	}

	/**
	 * Returns the host name when available or the IP address in string
	 * representation. <br/>
	 * Domain socket address returns {@code null}.
	 *
	 * @return the host address
	 */

	String host();

	/**
	 * Returns the host name when available or {@code null} <br/>
	 * Domain socket address returns {@code null}.
	 *
	 * @return the host name
	 */

	String hostName();

	/**
	 * Returns the host IP address when available or {@code null} as a String. <br/>
	 * Domain socket address returns {@code null}.
	 *
	 * @return the host address
	 */

	String hostAddress();

	/**
	 * Returns the port result.
	 *
	 * @return the address port or {@code -1} for a domain socket
	 */

	int port();

	/**
	 * Returns the textual range of ports result.
	 *
	 * @return the address port range
	 *         <p>
	 *         Etc: "44501..44510"
	 */

	String portRange();

	/**
	 * Returns the path result.
	 *
	 * @return the domain socket path or {@code null} for a inet socket address.
	 */

	String path();

	/**
	 * Tests whether inet socket is set.
	 *
	 * @return {@code true} for an inet socket address
	 */

	boolean isInetSocket();

	/**
	 * Tests whether domain socket is set.
	 *
	 * @return {@code true} for an domain socket address
	 */

	boolean isDomainSocket();

}
