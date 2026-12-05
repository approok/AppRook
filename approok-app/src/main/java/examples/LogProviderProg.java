package examples;

import java.util.Arrays;

import com.approok.app.ApplicationBuilder;
import com.approok.core.SslConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookApplication;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.eventbus.EventBusConfig;
import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.json.JsonObject;
import com.approok.core.log.ConsoleLogOutputProvider;
import com.approok.core.log.EventBusLogOutputConfig;
import com.approok.core.log.EventBusLogOutputProvider;
import com.approok.core.log.Logger;
import com.approok.core.security.AccessEntry;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;

/** Publishes sample records from a logger with an event bus output provider. */
public class LogProviderProg {

	/** Creates a log provider prog with default field values. */
	public LogProviderProg() {
	}

	/**
	 * Runs the log provider prog example with its configured inputs.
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

		ApplicationBuilder.standart().setCluster(true).name("event-bus-1").setEventBusConfig(eventBusConfig)
				.setClusterConfig(clusterConfig).build(EventBusApplication.class, handler -> {
					if (handler.succeeded()) {
						handler.result().<AppRookApplication>deploy(handlerDeploy -> {
							if (handlerDeploy.succeeded()) {
								testEventBus(handlerDeploy.result());
							} else {
								handlerDeploy.cause().printStackTrace();
							}
						});
					}
				});
	}

	static int l = 0;

	private static void testEventBus(AppRookApplication result) {

		EventBusLogOutputConfig eventBusLogOutputConfig = new EventBusLogOutputConfig("test-log");
		
		EventBusLogOutputProvider eventBusLogOutputProvider = new EventBusLogOutputProvider(result, eventBusLogOutputConfig);
		
		Logger.create().addLogOutputProvider(eventBusLogOutputProvider)
		.addConsoleOutputProvider()
		.warn("test warn");

	}

}
