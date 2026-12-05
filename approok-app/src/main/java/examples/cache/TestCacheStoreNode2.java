package examples.cache;

import examples.ExampleTls;


import com.approok.app.ApplicationBuilder;
import com.approok.cache.CacheConfig;
import com.approok.cache.CacheGroup;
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
import com.approok.core.type.CacheMode;
import com.approok.core.type.DiscoveryType;
import com.approok.core.type.QueueCapacityMode;

/** Deploys the companion store node for the clustered cache query example. */
public class TestCacheStoreNode2 {

	/** Creates a test cache store node2 with default field values. */
	public TestCacheStoreNode2() {
	}

	private static final String CLUSTER_NAME = "wilabs-cluster";
	private static final String NODE_NAME = "test-cache-store";
	private static final String CACHE_NAME = "test-cache";

	/**
	 * Runs the test cache store node2 example with its configured inputs.
	 *
	 * @param args command-line arguments
	 */
	public static void main(String[] args) {
		SocketAddress localAddressComm = SocketAddress.inetSocketAddress(44902, "127.0.0.1");

		ClusterConfig clusterConfig = new ClusterConfig(CLUSTER_NAME);
		clusterConfig.setSslConfiguration(buildSslConfig());
		clusterConfig
				.setDiscoverySpiConfig(new DiscoveryConfig().setDiscoveryType(DiscoveryType.HTTP)
						.setDiscoveryServerAddress("https://localhost:2021/dsc/")
						.setReconnectAttempts(-1).setReconnectInterval(2000))
				.setCommunicationSpiConfig((CommunicationSpiConfig) new CommunicationSpiConfig(localAddressComm)
						.setReconnectAttempts(3).setReconnectInterval(1000).setMessageResponseTimeout(5000)
						.setReceiveBufferSize(100000).setSendBufferSize(100000));

		EventBusConfig eventBusConfig = new EventBusConfig();
		eventBusConfig.withAccessEntry(AccessEntry.any());
		eventBusConfig.setQueueSizeMode(QueueCapacityMode.ACCEPT_NEW);
		eventBusConfig.setRequestQueueSize(10);

		ApplicationBuilder.standart().setCluster(true).name(NODE_NAME).setEventBusConfig(eventBusConfig)
				.setClusterConfig(clusterConfig).build(EventBusApplication.class, handler -> {
					if (handler.failed()) {
						handler.cause().printStackTrace();
						return;
					}

					handler.result().<AppRookApplication>deploy(handlerDeploy -> {
						if (handlerDeploy.failed()) {
							handlerDeploy.cause().printStackTrace();
							return;
						}
						createCache(handlerDeploy.result());
					});
				});
	}

	private static SslConfig buildSslConfig() {
		SslConfig sslConfiguration = new SslConfig().setSsl(true);

		sslConfiguration.setKeyStoreFilePath(ExampleTls.keyStore())
				.setKeyStorePassword(ExampleTls.password())
				.setTrustStoreFilePath(ExampleTls.keyStore())
				.setTrustStorePassword(ExampleTls.password())
				.setKeyStoreAlias(ExampleTls.ALIAS);
		sslConfiguration.setKeyStoreType("JKS");
		sslConfiguration.setTrustStoreType("JKS");

		return sslConfiguration;
	}

	private static void createCache(AppRookApplication app) {
		app.caching().createOrGetCache(new CacheConfig<JsonObject>(CACHE_NAME)
				.setCacheMode(CacheMode.PARTITIONED)
				.setStoreGroup(CacheGroup.nodeName(NODE_NAME)), cache -> {
					// cache is created/available on this node
				});
	}
}