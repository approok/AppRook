package com.approok.core.utils;

import com.approok.core.socket.SocketAddress;
import org.apache.commons.net.util.SubnetUtils;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;

/** Resolves addresses and finds local interfaces for a requested IP address or subnet. */
public class UtilNetwork {

	/** Creates a helper for network address operations. */
	public UtilNetwork() {
	}

	/**
	 * Gets list of {@link SocketAddress} from the given subnet and port combination
	 *
	 * <p>
	 * Subnet-port combination must be in the formats:
	 * <ul>
	 * <li>Subnets -> (e.g. 192.168.0.0/24, 9.9.9.9/16, etc) port sets to "0"</li>
	 * <li>Subnets and port -> (e.g. 127.0.0.1/24:47500, 127.0.0.1/24:47501,
	 * etc)</li>
	 * <li>IP address and port range -> (e.g.
	 * 127.0.0.1/24:47500..47510,127.0.0.1/24:47501..47504, etc)</li>
	 * </ul>
	 *
	 * @param subnet subnet for this operation
	 * @return the socket addresses from subnet
	 * @throws Exception the requested socket addresses from subnet cannot be obtained
	 */
	public static List<SocketAddress> getSocketAddressesFromSubnet(String subnet) throws Exception {

		if (!subnet.contains("/")) {
			throw new Exception("\"invalid Subnet syntax: \" + subnet + \" Valid subnet must match the 0.0.0.0/0 syntax \"");
		}
		List<SocketAddress> result = new ArrayList<SocketAddress>();

		String subnetDef = subnet.split(":")[0];

		SubnetUtils utils = new SubnetUtils(subnetDef);

		String[] allIps = utils.getInfo().getAllAddresses();

		for (int i = 0; i < allIps.length; i++) {
			String address = allIps[i];
			if (subnet.contains(":")) {
				String port = subnet.split(":")[1];
				if (port.contains("..")) {

					int startPort = Integer.valueOf(port.split("\\.\\.")[0]);
					int endPort = Integer.valueOf(port.split("\\.\\.")[1]);

					for (int j = startPort; j <= endPort; j++) {
						result.add(SocketAddress.inetSocketAddress(j, address));
					}
				} else {
					result.add(SocketAddress.inetSocketAddress(Integer.valueOf(port), address));
				}
			} else {
				result.add(SocketAddress.inetSocketAddress(0, address));
			}
		}

		return result;
	}

	/**
	 * Gets list of {@link SocketAddress} from the given IP and port combination
	 *
	 * <p>
	 * Ip-port combination must be in the formats:
	 * <ul>
	 * <li>IP address (e.g. 127.0.0.1, 9.9.9.9, etc) port sets to "0"</li>
	 * <li>IP address and port (e.g. 127.0.0.1:47500, 9.9.9.9:47501, etc)</li>
	 * <li>IP address and port range (e.g. 127.0.0.1:47500..47510,
	 * 9.9.9.9:47501..47504, etc);</li>
	 * <li>Hostname (e.g. host1.com, host2, etc);</li>
	 * <li>Hostname and port (e.g. host1.com:47500, host2:47502, etc).</li>
	 * <li>Hostname and port range (e.g. host1.com:47500..47510, host2:47502..47508,
	 * etc).</li>
	 * </ul>
	 *
	 * @param ip IP for this operation
	 * @return the socket addresses from IP
	 * @throws Exception the requested socket addresses from IP cannot be obtained
	 */
	public static List<SocketAddress> getSocketAddressesFromIP(String ip) throws Exception {

		List<SocketAddress> result = new ArrayList<SocketAddress>();

		String ipDef = ip.split(":")[0];

		if (ip.contains(":")) {
			String port = ip.split(":")[1];
			if (port.contains("..")) {
				int startPort = Integer.valueOf(port.split("\\.\\.")[0]);
				int endPort = Integer.valueOf(port.split("\\.\\.")[1]);

				for (int j = startPort; j <= endPort; j++) {
					result.add(SocketAddress.inetSocketAddress(j, ipDef));
				}
			} else {
				result.add(SocketAddress.inetSocketAddress(Integer.valueOf(port), ipDef));
			}
		} else {
			result.add(SocketAddress.inetSocketAddress(0, ip));
		}

		return result;
	}

	/**
	 * Get available InetAddress address from the give subnet
	 * <p>
	 * if the given subnet not match the any IP address on the available network
	 * interfaces then returns null
	 *
	 * @param subnet subnet for this operation
	 * @return the available IP address from subnet result
	 * @throws Exception the operation reports an error
	 */
	public static InetAddress availableIpAddressFromSubnet(String subnet) throws Exception {

		Enumeration<NetworkInterface> networkInterfaces = NetworkInterface.getNetworkInterfaces();

		List<SocketAddress> ipAddress = UtilNetwork.getSocketAddressesFromSubnet(subnet);

		while (networkInterfaces.hasMoreElements()) {
			NetworkInterface networkInterface = (NetworkInterface) networkInterfaces.nextElement();
			Enumeration<InetAddress> inetAddresses = networkInterface.getInetAddresses();
			while (inetAddresses.hasMoreElements()) {
				InetAddress inetAddress = (InetAddress) inetAddresses.nextElement();
				if (inetAddress instanceof Inet4Address) {
					if (ipAddress.stream().anyMatch(p -> inetAddress.getHostAddress().equals(p.host()))) {
						return inetAddress;
					}
				}
			}
		}

		return null;
	}

}
