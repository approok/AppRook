package com.approok.test1;

import java.util.Arrays;

import com.approok.app.ApplicationBuilder;
import com.approok.core.app.EventBusApplication;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.eventbus.EventBusConfig;
import com.approok.core.security.AccessEntry;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;

/** Starts a clustered event bus node that listens for publications from the companion example. */
public class L1_EventBusApp {

	/** Creates a l1 event bus app with default field values. */
	public L1_EventBusApp() {
	}

	/**
	 * Deploys and registers the example consumer.
	 *
	 * @param args command-line arguments, which are ignored
	 */
	public static void main(String[] args) {

		SocketAddress localAddressDiscovery = SocketAddress.inetSocketAddress(44601, "127.0.0.1");
		SocketAddress localAddressComm = SocketAddress.inetSocketAddress(44301, "127.0.0.1");

		// EventBusApplication application = new EventBusApplication("l1_eb1",
		// AppRookConfig.defaultConfig());

		ClusterConfig clusterConfig = new ClusterConfig("approok-example");
		clusterConfig
				.setDiscoverySpiConfig(
						new DiscoveryConfig(localAddressDiscovery).setIps(Arrays.asList("127.0.0.1:44601..44602")))
				.setCommunicationSpiConfig(new CommunicationSpiConfig(localAddressComm));

		EventBusConfig eventBusConfig = new EventBusConfig();
		eventBusConfig.withAccessEntry(AccessEntry.any());

		ApplicationBuilder.standart().setCluster(true).name("demo-receiver").setClusterConfig(clusterConfig)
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

		result.eventBus().consumer("demo.messages", hndlrCnsm -> {

			System.out.println(hndlrCnsm.getPayload().toString());

		});

	}

}
