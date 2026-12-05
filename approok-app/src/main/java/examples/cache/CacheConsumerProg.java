package examples.cache;

import examples.ExampleTls;

import static com.approok.cache.query.expr.Q.key;


import com.approok.app.ApplicationBuilder;
import com.approok.cache.query.expr.CacheQuery;
import com.approok.core.SslConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookApplication;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.eventbus.EventBusConfig;
import com.approok.core.json.JsonObject;
import com.approok.core.security.AccessEntry;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.type.DiscoveryType;
import com.approok.core.type.QueueCapacityMode;

/** Deploys a cache client and queries an existing cache by name. */
public class CacheConsumerProg {

	/** Creates a cache consumer prog with default field values. */
	public CacheConsumerProg() {
	}

	/**
	 * Runs the cache consumer prog example with its configured inputs.
	 *
	 * @param args command-line arguments
	 */
	public static void main(String[] args) {

		SocketAddress localAddressComm = SocketAddress.inetSocketAddress(44803, "localhost");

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
						new DiscoveryConfig()
								.setDiscoveryType(DiscoveryType.HTTP).setDiscoveryServerAddress("https://localhost:2021/dsc/"))
				.setCommunicationSpiConfig((CommunicationSpiConfig) new CommunicationSpiConfig(localAddressComm)
						.setReconnectAttempts(3).setReconnectInterval(1000).setMessageResponseTimeout(5000)
						.setReceiveBufferSize(100000).setSendBufferSize(100000));

		EventBusConfig eventBusConfig = new EventBusConfig();
		eventBusConfig.withAccessEntry(AccessEntry.any());
		eventBusConfig.setQueueSizeMode(QueueCapacityMode.ACCEPT_NEW);
		eventBusConfig.setRequestQueueSize(10);
		ApplicationBuilder.standart().setCluster(true).name("cache-node-2").setEventBusConfig(eventBusConfig)
				.setClusterConfig(clusterConfig).build(EventBusApplication.class, handler -> {
					if (handler.succeeded()) {
						handler.result().<AppRookApplication>deploy(handlerDeploy -> {
							if (handlerDeploy.succeeded()) {

								createCache(handlerDeploy.result());
							addEntries("TEST", handlerDeploy.result());
							} else {
								handlerDeploy.cause().printStackTrace();
							}
						});
					}
				});

	}

	private static void createCache(AppRookApplication app) {

		showCacheData(app, "cache-1");

	}
	private static void showCacheData(AppRookApplication app, String cacheName) {
		CacheQuery query = key().eq("test").end();
		app.caching().getCache(cacheName).query(query, result -> {
			if (result.failed()) {
				System.err.println("The example cache query failed.");
				return;
			}
			System.out.println("Matched " + result.result().getReturned() + " demo cache records.");
		});
	}

	private static void addEntries(String queueName, AppRookApplication application) {

		for (int i = 0; i < 5; i++) {

			TestQueueEntry entry = new TestQueueEntry("test "+i);
			application.queueManager().addQueueEntries("TEST", entry);

		}

	}

}
