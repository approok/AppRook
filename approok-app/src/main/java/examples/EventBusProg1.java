package examples;

import java.util.Arrays;

import com.approok.app.ApplicationBuilder;
import com.approok.core.SslConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookApplication;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.eventbus.EventBusConfig;
import com.approok.core.security.AccessEntry;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.type.QueueCapacityMode;

/**
 * Deploys a cluster node, registers an event bus consumer, and sends a message directly to another node when discovered.
 */
public class EventBusProg1 {

	/** Creates an event bus prog1 with default field values. */
	public EventBusProg1() {
	}

	/**
	 * Runs the event bus prog1 example with its configured inputs.
	 *
	 * @param args command-line arguments
	 */
	public static void main(String[] args) {

		SocketAddress localAddressDiscovery = SocketAddress.inetSocketAddress(44601, "127.0.0.1");
		SocketAddress localAddressComm = SocketAddress.inetSocketAddress(44301, "127.0.0.1");

		ClusterConfig clusterConfig = new ClusterConfig("approok-example");

		SslConfig sslConfiguration = new SslConfig().setSsl(true);

		sslConfiguration.setKeyStoreFilePath(ExampleTls.keyStore()).setKeyStorePassword(ExampleTls.password())
				.setTrustStoreFilePath(ExampleTls.keyStore()).setTrustStorePassword(ExampleTls.password())
				.setKeyStoreAlias(ExampleTls.ALIAS);
		sslConfiguration.setKeyStoreType("JKS");
		sslConfiguration.setTrustStoreType("JKS");

		clusterConfig.setSslConfiguration(sslConfiguration);

		clusterConfig
				.setDiscoverySpiConfig(
						new DiscoveryConfig(localAddressDiscovery).setReconnectAttempts(3).setReconnectInterval(1000)
								.setIps(Arrays.asList("127.0.0.1:44600..44610")).setLocalAddress(localAddressDiscovery))
				.setCommunicationSpiConfig((CommunicationSpiConfig) new CommunicationSpiConfig(localAddressComm)
						.setReconnectAttempts(3).setReconnectInterval(1000).setMessageResponseTimeout(5000)
						.setReceiveBufferSize(100000).setSendBufferSize(100000));

		EventBusConfig eventBusConfig = new EventBusConfig();
		eventBusConfig.withAccessEntry(AccessEntry.any());
		eventBusConfig.setQueueSizeMode(QueueCapacityMode.ACCEPT_NEW);
		eventBusConfig.setRequestQueueSize(10);
		ApplicationBuilder.standart().setCluster(true).name("event-bus-1").setEventBusConfig(eventBusConfig)
				.setClusterConfig(clusterConfig).build(EventBusApplication.class, handler -> {
					if (handler.succeeded()) {
						handler.result().<AppRookApplication>deploy(handlerDeploy -> {
							if (handlerDeploy.succeeded()) {
							    
								testLooper(handlerDeploy.result());
							
								testEventBus(handlerDeploy.result());
							} else {
								handlerDeploy.cause().printStackTrace();
							}
						});
					}
				});
	}

	private static void testLooper(AppRookApplication result) {
	
	

	}

	static int l = 0;

	private static void testEventBus(AppRookApplication result) {

		for (ClusterNode node : result.cluster().getRemoteNodes()) {
			result.messaging().send(node, Buffer.buffer("test message")).onSuccess(s -> {
				System.out.println(s.succeeded());
			});

		}

		result.eventBus().consumer("test-consumer", h -> {
			if (h.succeeded()) {
				System.out.println("Event bus example received a message.");
				h.replySuccess(h.getBodyAsJsonObject());
			} else {
				h.cause().printStackTrace();
			}
		});

	}

}
