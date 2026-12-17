package com.approok.core.cluster;

import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.UUID;

import com.approok.core.Context;
import com.approok.core.app.SecurityProfile;
import com.approok.core.app.WiApplication;
import com.approok.core.socket.spi.CommunicationSpiConfig;

import io.netty.handler.ssl.ClientAuth;
import io.netty.util.NetUtil;

/** Checks the local settings for the TCP cluster topology before either listener starts. */
final class TcpClusterStartup {
	private TcpClusterStartup() {}

	static void validate(Context context, ClusterConfig cluster) {
		var node = cluster.getCommunicationSpiConfig();
		var discovery = cluster.getDiscoverySpiConfig();
		boolean requiresTls = profile(context) != SecurityProfile.DEVELOPMENT
				|| cluster.getSslConfiguration().isSsl() || selectsTls(node) || selectsTls(discovery);

		InetAddress nodeAddress = localBind("Node TCP", node);
		InetAddress discoveryAddress = localBind("TCP Discovery", discovery);
		if (!requiresTls && nodeAddress.isLoopbackAddress() && discoveryAddress.isLoopbackAddress()) return;

		checkTlsSettings("Node TCP", node);
		checkTlsSettings("TCP Discovery", discovery);
		checkClusterId(cluster.getClusterId());
		node.setRequirePeerAuthentication(true);
	}

	private static SecurityProfile profile(Context context) {
		if (context instanceof WiApplication application) {
			try {
				return SecurityProfile.forDeployment(application);
			} catch (IllegalStateException notDeployed) {
				// Direct cluster creation has no selected application profile.
			}
		}
		return SecurityProfile.PRODUCTION;
	}

	private static boolean selectsTls(CommunicationSpiConfig config) {
		var server = config.getServerConfig();
		var client = config.getClientConfig();
		return config.isRequirePeerAuthentication() || config.isSsl() || server.isSsl() || client.isSsl()
				|| server.getKeyStoreConfig() != null || server.getTrustStoreConfig() != null
				|| client.getKeyStoreConfig() != null || client.getTrustStoreConfig() != null;
	}

	private static InetAddress localBind(String transport, CommunicationSpiConfig config) {
		var declared = config.getLocalAddress();
		String host = declared != null && declared.isInetSocket() ? declared.host() : null;
		var address = host == null ? null : NetUtil.createInetAddressFromIpAddressString(host);
		if (address == null || address.isAnyLocalAddress() || !host.equals(config.getServerConfig().getHost())) {
			throw new IllegalArgumentException(transport + " requires an explicit local IP bind address");
		}
		try {
			if (NetworkInterface.getByInetAddress(address) == null) {
				throw new IllegalArgumentException(transport + " bind IP must belong to a local interface");
			}
		} catch (SocketException failure) {
			throw new IllegalStateException("Cannot verify the local " + transport + " bind address", failure);
		}
		return address;
	}

	private static void checkTlsSettings(String transport, CommunicationSpiConfig config) {
		var server = config.getServerConfig();
		var client = config.getClientConfig();
		if (!server.isSsl() || server.getClientAuth() != ClientAuth.REQUIRE
				|| server.getKeyStoreConfig() == null || server.getTrustStoreConfig() == null
				|| !client.isSsl() || client.isTrustAll()
				|| client.getKeyStoreConfig() == null || client.getTrustStoreConfig() == null) {
			throw new IllegalArgumentException(transport + " requires TLS with explicit client and server key and trust stores");
		}
	}

	private static void checkClusterId(String clusterId) {
		if (clusterId != null) {
			try {
				if (UUID.fromString(clusterId).toString().equals(clusterId)) return;
			} catch (IllegalArgumentException invalid) {
				// Report the configuration field for every invalid representation.
			}
		}
		throw new IllegalArgumentException("TCP cluster TLS requires clusterId as a canonical lowercase UUID");
	}
}
