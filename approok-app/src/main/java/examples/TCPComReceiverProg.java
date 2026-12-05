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
import com.approok.core.security.AccessEntry;
import com.approok.core.socket.ClusterMessageReceiver;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;

/**
 * Deploys the receive side of the TCP communication example with matching discovery and transport settings.
 */
public class TCPComReceiverProg {

	/** Creates a TCP communication receiver prog with default field values. */
	public TCPComReceiverProg() {
	}

	/**
	 * Runs the TCP communication receiver prog example with its configured inputs.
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
				.setDiscoverySpiConfig(new DiscoveryConfig(localAddressDiscovery)
						.setIps(Arrays.asList("127.0.0.1:44600..44610")).setLocalAddress(localAddressDiscovery))
				.setCommunicationSpiConfig((CommunicationSpiConfig) new CommunicationSpiConfig(localAddressComm)
						.setReceiveBufferSize(100).setSendBufferSize(100));

		EventBusConfig eventBusConfig = new EventBusConfig();
		eventBusConfig.withAccessEntry(AccessEntry.any());

		ApplicationBuilder.standart().setCluster(true).name("t1").setEventBusConfig(eventBusConfig)
				.setClusterConfig(clusterConfig).build(EventBusApplication.class, handler -> {
					if (handler.succeeded()) {
						handler.result().<AppRookApplication>deploy(handlerDeploy -> {
							if (handlerDeploy.succeeded()) {
								testCom(handlerDeploy.result());
							} else {
								handlerDeploy.cause().printStackTrace();
							}

						});
					}
				});

		while (true) {
			try {
				Thread.sleep(100);
			} catch (InterruptedException e) {
				// TODO Auto-generated catch block
				e.printStackTrace();
			}

		}
	}

	private static void testCom(AppRookApplication result) {
		System.out.println("Message Receiver initialized");
		result.messaging().setClusterMessageReceiver(new ClusterMessageReceiver() {

			@Override
			public void messageReceived(AbstractInteractMessage message) {
				System.out.println("TCP communication example received a message.");
				Buffer b = Buffer.buffer();
				for (int i = 0; i < 2000; i++) {
					b.appendString("A");

				}
				message.replySuccess(b);

			}
		});

	}

}
