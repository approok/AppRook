package com.approok.test1;

import java.util.Arrays;

import com.approok.app.ApplicationBuilder;
import com.approok.core.app.EventBusApplication;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.eventbus.EventBusConfig;
import com.approok.core.security.AccessEntry;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;

/** Starts a clustered event bus node and publishes a message after deployment. */
public class L1_EventBusApp2 {

	/** Creates a l1 event bus app2 with default field values. */
	public L1_EventBusApp2() {
	}

	/**
	 * Deploys the publisher using the example's configured cluster settings.
	 *
	 * @param args command-line arguments, which are ignored
	 */
	public static void main(String[] args) {

		SocketAddress localAddressDiscovery = SocketAddress.inetSocketAddress(44602, "127.0.0.1");
		SocketAddress localAddressComm = SocketAddress.inetSocketAddress(44302, "127.0.0.1");

		// EventBusApplication application = new EventBusApplication("l1_eb1",
		// AppRookConfig.defaultConfig());

		ClusterConfig clusterConfig = new ClusterConfig("approok-example");
		clusterConfig
				.setDiscoverySpiConfig(
						new DiscoveryConfig(localAddressDiscovery).setIps(Arrays.asList("127.0.0.1:44601..44602")))
				.setCommunicationSpiConfig(new CommunicationSpiConfig(localAddressComm));

		EventBusConfig eventBusConfig = new EventBusConfig();
		eventBusConfig.withAccessEntry(AccessEntry.any());

		ApplicationBuilder.standart().setCluster(true).name("demo-sender").setClusterConfig(clusterConfig)
				.setEventBusConfig(eventBusConfig).build(EventBusApplication.class, hndlrBuild -> {

					if (hndlrBuild.succeeded()) {
						hndlrBuild.result().deploy(hndlrDply -> {

							if (hndlrBuild.succeeded()) {

								testComm(hndlrBuild.result());

							} else {

							}

						});

					} else {

					}

				});

	}

	private static void testComm(EventBusApplication result) {

		result.eventBus().publish("demo.messages", Buffer.buffer("Hello from the demo sender"));

	}

}
