package examples;

import java.util.Arrays;

import com.approok.app.ApplicationBuilder;
import com.approok.core.SslConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookApplication;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.eventbus.EventBusConfig;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.TCPMessage;
import com.approok.core.security.AccessEntry;
import com.approok.core.socket.ClusterMessageReceiver;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.socket.tcp.TCPServerConfig;

/**
 * Deploys the sending side of the TCP communication example and issues requests from the running application.
 */
public class TCPComRequestProg {

	/** Creates a TCP communication request prog with default field values. */
	public TCPComRequestProg() {
	}

	/**
	 * Runs the TCP communication request prog example with its configured inputs.
	 *
	 * @param args command-line arguments
	 */
	public static void main(String[] args) {

		SocketAddress localAddressDiscovery = SocketAddress.inetSocketAddress(44602, "127.0.0.1");
		SocketAddress localAddressComm = SocketAddress.inetSocketAddress(44302, "127.0.0.1");

		ClusterConfig clusterConfig = new ClusterConfig("approok-example");

		SslConfig sslConfiguration = new SslConfig().setSsl(true);

		sslConfiguration.setKeyStoreFilePath(ExampleTls.keyStore()).setKeyStorePassword(ExampleTls.password())
				.setTrustStoreFilePath(ExampleTls.keyStore()).setTrustStorePassword(ExampleTls.password())
				.setKeyStoreAlias(ExampleTls.ALIAS);
		sslConfiguration.setKeyStoreType("JKS");
		sslConfiguration.setTrustStoreType("JKS");
		clusterConfig.setSslConfiguration(sslConfiguration);

		clusterConfig
				.setDiscoverySpiConfig(new DiscoveryConfig(localAddressDiscovery).setIps(Arrays.asList("127.0.0.1:44600..44610"))
						.setLocalAddress(localAddressDiscovery))
				.setCommunicationSpiConfig((CommunicationSpiConfig) 
						new CommunicationSpiConfig(localAddressComm).setLocalAddress(localAddressComm)
						.setReceiveBufferSize(500).setSendBufferSize(500));

		EventBusConfig eventBusConfig = new EventBusConfig();
		eventBusConfig.withAccessEntry(AccessEntry.any());

		ApplicationBuilder.standart().setCluster(true).name("t2").setEventBusConfig(eventBusConfig)
				.setClusterConfig(clusterConfig).build(EventBusApplication.class, handler -> {
					if (handler.succeeded()) {
						handler.result().<AppRookApplication>deploy(handlerDeploy -> {
							if (handlerDeploy.succeeded()) {
								//testComRequest(handlerDeploy.result());
							} else {
								handlerDeploy.cause().printStackTrace();
							}

						});
					}
				});

		while (true) {
			try {
				Thread.sleep(1000);
			} catch (InterruptedException e) {
				// TODO Auto-generated catch block
				e.printStackTrace();
			}

		}
	}

	private static void testComRequest(AppRookApplication result) {

		Buffer b = Buffer.buffer();
		for (int i = 0; i < 2000; i++) {
			b.appendString("A");

		}

		result.messaging().sendByNodeName("t1", b);

		result.messaging().setClusterMessageReceiver(new ClusterMessageReceiver() {

			@Override
			public void messageReceived(AbstractInteractMessage message) {
				System.out.println("TCP communication example received a reply.");
			}
		});
	}

}
