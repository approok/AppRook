package examples;

import java.util.Arrays;

import com.approok.app.ApplicationBuilder;
import com.approok.core.SslConfig;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.eventbus.EventBusConfig;
import com.approok.core.security.AccessEntry;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.web.app.GatewayApplication;
import com.approok.web.config.HttpServerConfig;

/** Builds and deploys a gateway with programmatic endpoint and cluster settings. */
public class GatewayProg {

	/** Creates a gateway prog with default field values. */
	public GatewayProg() {
	}

	/**
	 * Runs the gateway prog example with its configured inputs.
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
		sslConfiguration.setSslEngine("OpenSSL");
		clusterConfig.setSslConfiguration(sslConfiguration);

		clusterConfig
				.setDiscoverySpiConfig(new DiscoveryConfig(localAddressDiscovery)
						.setIps(Arrays.asList("127.0.0.1:44600..44610")).setLocalAddress(localAddressDiscovery))
				.setCommunicationSpiConfig((CommunicationSpiConfig) new CommunicationSpiConfig(localAddressComm)
						.setMessageResponseTimeout(5000).setReceiveBufferSize(100000).setSendBufferSize(100000));

		EventBusConfig eventBusConfig = new EventBusConfig();
		eventBusConfig.withAccessEntry(AccessEntry.any());


		HttpServerConfig endPointConfig = new HttpServerConfig().setPort(43100)
				.withAccessEntry(AccessEntry.host("127.0.0.1"));

		endPointConfig.setSslConfiguration(sslConfiguration);
		endPointConfig.setSsl(true);

		ApplicationBuilder.standart().setCluster(true).name("t1").setEventBusConfig(eventBusConfig)
				.withEndpointConfig(endPointConfig).setClusterConfig(clusterConfig)
				.build(GatewayApplication.class, handler -> {
					if (handler.succeeded()) {
						handler.result().deploy(handlerDeploy -> {
							if (handlerDeploy.succeeded()) {
						

								testHttpServer((GatewayApplication) handlerDeploy.result());
							} else {
								handlerDeploy.cause().printStackTrace();
							}
						});
					}
				});
	}

	private static void testHttpServer(GatewayApplication result) {

	}

}
