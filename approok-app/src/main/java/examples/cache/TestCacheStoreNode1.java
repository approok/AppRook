package examples.cache;

import examples.ExampleTls;

import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;

import com.approok.app.ApplicationBuilder;
import com.approok.cache.CacheConfig;
import com.approok.cache.CacheGroup;
import com.approok.core.SslConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookApplication;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.eventbus.EventBusConfig;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.security.AccessEntry;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.type.CacheMode;
import com.approok.core.type.DiscoveryType;
import com.approok.core.type.QueueCapacityMode;

/** Deploys the first store node for the clustered cache query example. */
public class TestCacheStoreNode1 {

	/** Creates a test cache store node1 with default field values. */
	public TestCacheStoreNode1() {
	}

	private static final String CLUSTER_NAME = "wilabs-cluster";
	private static final String NODE_NAME = "test-cache-store";
	private static final String CACHE_NAME = "test-cache";

	/**
	 * Runs the test cache store node1 example with its configured inputs.
	 *
	 * @param args command-line arguments
	 */
	public static void main(String[] args) {
		SocketAddress localAddressComm = SocketAddress.inetSocketAddress(44901, "127.0.0.1");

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
						createCacheAndLoad(handlerDeploy.result());
					});
				});
	}

	private static SslConfig buildSslConfig() {
		SslConfig sslConfiguration = new SslConfig().setSsl(true);
		applyCommonSsl(sslConfiguration);
		return sslConfiguration;
	}

	private static void applyCommonSsl(SslConfig sslConfiguration) {
		sslConfiguration.setKeyStoreFilePath(ExampleTls.keyStore())
				.setKeyStorePassword(ExampleTls.password())
				.setTrustStoreFilePath(ExampleTls.keyStore())
				.setTrustStorePassword(ExampleTls.password())
				.setKeyStoreAlias(ExampleTls.ALIAS);
		sslConfiguration.setKeyStoreType("JKS");
		sslConfiguration.setTrustStoreType("JKS");
	}

	private static void createCacheAndLoad(AppRookApplication app) {
		app.caching().createOrGetCache(new CacheConfig<JsonObject>(CACHE_NAME)
				.setCacheMode(CacheMode.PARTITIONED)
				.setStoreGroup(CacheGroup.nodeName(NODE_NAME)), cache -> {
					insertDummyData(app);
				});
	}

	private static void insertDummyData(AppRookApplication app) {
		final int total = 10_000;
		AtomicInteger done = new AtomicInteger();

		app.runOnContext(v -> {
			for (int i = 1; i <= total; i++) {
				String customerId = "C-" + i;
				String name = (i % 250 == 0) ? "Example Customer A" : ((i % 100 == 0) ? "Example Customer B" : "Example Customer C");
				int age = (i % 15 == 0) ? 17 : (18 + (i % 50));

				JsonArray orders = new JsonArray();
				int orderCount = 1 + (i % 3);
				for (int j = 1; j <= orderCount; j++) {
					String oId = (j == orderCount && i % 200 == 0) ? "G2" : ("O" + i + "-" + j);
					double totalVal = 50 + ThreadLocalRandom.current().nextInt(1, 500);
					orders.add(new JsonObject().put("id", oId).put("total", totalVal));
				}

				JsonObject value = new JsonObject()
						.put("customer", new JsonObject().put("id", customerId).put("name", name).put("age", age))
						.put("orders", orders)
						.put("meta", new JsonObject().put("deleted", null));

				app.caching().getCache(CACHE_NAME).put(i, value).onComplete(res -> {
					int d = done.incrementAndGet();
					if (d % 1000 == 0) {
						System.out.println("[" + NODE_NAME + "] Inserted " + d + "/" + total);
					}
					if (res.failed()) {
						res.cause().printStackTrace();
					}
				});
			}
		});
	}
}