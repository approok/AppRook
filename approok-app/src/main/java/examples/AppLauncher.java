package examples;

import java.nio.file.Path;

import com.approok.app.ApplicationBuilder;
import com.approok.core.SslConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.eventbus.EventBusConfig;
import com.approok.core.security.AccessEntry;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.type.DiscoveryType;

/** Starts the event bus nodes used in the HTTP discovery example. */
public class AppLauncher {

	/** Creates a launcher for the example event bus nodes. */
	public AppLauncher() {
	}

	
	/** Starts the TLS load example against an existing HTTPS discovery server on port 2021. */
	public void launchApp() {

		
		for (int i = 0; i < 80; i++) {
			deployEBApp( 44305+i);
			try {
				Thread.sleep(400);
			} catch (InterruptedException e) {
				// TODO Auto-generated catch block
				e.printStackTrace();
			}
		}
		
	}
	
	/**
	 * Builds and deploys an event bus node configured with a caller-selected communication port.
	 *
	 * @param commPort cluster communication port for this node
	 * @throws IllegalStateException if the local TLS credentials have not been configured
	 */
	public void deployEBApp(int commPort) {
		String password = ExampleTls.password();
		Path keyStore = ExampleTls.keyStore();

		SocketAddress localAddressComm = SocketAddress.inetSocketAddress(commPort, "127.0.0.1");

		ClusterConfig clusterConfig = new ClusterConfig("approok-example");

		SslConfig sslConfiguration = new SslConfig();

		sslConfiguration.setKeyStoreFilePath(keyStore).setKeyStorePassword(password)
				.setTrustStoreFilePath(keyStore).setTrustStorePassword(password)
				.setKeyStoreAlias(ExampleTls.ALIAS);
		sslConfiguration.setKeyStoreType("JKS");
		sslConfiguration.setTrustStoreType("JKS");
		sslConfiguration.setSsl(true);
		clusterConfig.setSslConfiguration(sslConfiguration);
		clusterConfig
				.setDiscoverySpiConfig(new DiscoveryConfig()
						.setDiscoveryType(DiscoveryType.HTTP)
						.setDiscoveryServerAddress("https://localhost:2021/dsc/"))				
				.setCommunicationSpiConfig((CommunicationSpiConfig) new CommunicationSpiConfig(localAddressComm)
						.setMessageResponseTimeout(5000).setReceiveBufferSize(100000).setSendBufferSize(100000));

		EventBusConfig eventBusConfig = new EventBusConfig();
		eventBusConfig.withAccessEntry(AccessEntry.any());

		AppRookConfig wc = AppRookConfig.defaultConfig();
		
		wc.setContextThreadCount(200);
		wc.setWorkerThreadCount(200);
		
		ApplicationBuilder.standart()
		.setAppRookConfig(wc)
		.setCluster(true).name("t5").setEventBusConfig(eventBusConfig)
				.setClusterConfig(clusterConfig).build(EventBusApplication.class, handler -> {
					if (handler.succeeded()) {
						handler.result().deploy(handlerDeploy -> {
							if (handlerDeploy.succeeded()) {

								
								handlerDeploy.result().eventBus().consumer("test-c", h->{
									System.out.println("Discovery example received a message.");
								});
								
							} else {
								handlerDeploy.cause().printStackTrace();
							}
						});
					}
				});
	}
}
