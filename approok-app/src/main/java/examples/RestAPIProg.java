package examples;

import java.util.Arrays;

import com.approok.app.ApplicationBuilder;
import com.approok.core.SslConfig;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.eventbus.EventBusConfig;
import com.approok.core.json.Json;
import com.approok.core.security.AccessEntry;
import com.approok.core.tls.JksConfig;
import com.approok.core.tls.SSLEngineConfig;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.web.app.RestAPIApplication;
import com.approok.web.config.HttpServerConfig;

import io.netty.handler.ssl.ClientAuth;

/** Builds and deploys a REST application with programmatic endpoint and cluster settings. */
public class RestAPIProg {

	/** Creates a rest API prog with default field values. */
	public RestAPIProg() {
	}

	/**
	 * Runs the rest API prog example with its configured inputs.
	 *
	 * @param args command-line arguments
	 */
	public static void main(String[] args) {

		SocketAddress localAddressDiscovery = SocketAddress.inetSocketAddress(44605, "127.0.0.1");
		SocketAddress localAddressComm = SocketAddress.inetSocketAddress(44305, "127.0.0.1");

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
						.setMessageResponseTimeout(5000).setReceiveBufferSize(100000).setSendBufferSize(100000));
		EventBusConfig eventBusConfig = new EventBusConfig();
		eventBusConfig.withAccessEntry(AccessEntry.any());

		SslConfig sslConfigurationep = new SslConfig().setSsl(true);

		sslConfiguration.setKeyStoreFilePath(ExampleTls.keyStore()).setKeyStorePassword(ExampleTls.password())
				.setTrustStoreFilePath(ExampleTls.keyStore()).setTrustStorePassword(ExampleTls.password())
				.setKeyStoreAlias(ExampleTls.ALIAS);
		
		HttpServerConfig endPointConfig =new HttpServerConfig().setHost("127.0.0.1").setPort(443)
				.setRootPath("t1");
		endPointConfig.setSsl(true);
	
	
		
		
		ApplicationBuilder.standart().setCluster(true).name("t5").setEventBusConfig(eventBusConfig)
				.withEndpointConfig(endPointConfig)
				.setClusterConfig(clusterConfig).build(RestAPIApplication.class, handler -> {
					if (handler.succeeded()) {
						handler.result().deploy(handlerDeploy -> {
							if (handlerDeploy.succeeded()) {
								testHttpServer((RestAPIApplication) handlerDeploy.result());
							} else {
								handlerDeploy.cause().printStackTrace();
							}
						});
					}
				});
	}

	private static void testHttpServer(RestAPIApplication result) {
		
		result.addRestController(new TestController());
	}

}
