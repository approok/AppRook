package examples.cache;

import examples.ExampleTls;

import static com.approok.cache.query.expr.Q.and;
import static com.approok.cache.query.expr.Q.key;
import static com.approok.cache.query.expr.Q.val;

import java.util.concurrent.atomic.AtomicLong;

import com.approok.app.ApplicationBuilder;
import com.approok.cache.CacheConfig;
import com.approok.cache.CacheGroup;
import com.approok.cache.query.expr.CacheQuery;
import com.approok.cache.query.expr.Expr;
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

import examples.cache.test.stress.RecordFactory;

/**
 * Deploys a companion store node and initializes a cache under the same name as the first example.
 */
public class CacheStoreProg2 {

	/** Creates a cache store prog2 with default field values. */
	public CacheStoreProg2() {
	}

	/**
	 * Runs the cache store prog2 example with its configured inputs.
	 *
	 * @param args command-line arguments
	 */
	public static void main(String[] args) {

		SocketAddress localAddressComm = SocketAddress.inetSocketAddress(44802, "127.0.0.1");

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
		ApplicationBuilder.standart().setCluster(true).name("cache-node-1").setEventBusConfig(eventBusConfig)
				.setClusterConfig(clusterConfig).build(EventBusApplication.class, handler -> {
					if (handler.succeeded()) {
						handler.result().<AppRookApplication>deploy(handlerDeploy -> {
							if (handlerDeploy.succeeded()) {

								// test1(handlerDeploy.result());
								createCache(handlerDeploy.result());
							} else {
								handlerDeploy.cause().printStackTrace();
							}
						});
					}
				});

	}

	private static void test1(AppRookApplication result) {
		Expr where = and(
				key().eq(1),
				val("customer.id").eq("2"),
				val("orders[0].total").gte(100));
		var query = new CacheQuery().where(where);

	}

	private static void createCache(AppRookApplication app) {

		app.caching().createOrGetCache(new CacheConfig<JsonObject>("cache-1")
				.setCacheMode(CacheMode.PARTITIONED)
				.setStoreGroup(CacheGroup.nodeName("cache-node-1")), hndrCrt -> {
					genData1(app, "cache-1");
					
				});

	}

	static AtomicLong atomicLong = new AtomicLong(0);


	private static void genData1(AppRookApplication app, String cacheName) {

		app.runOnContext(ac -> {
			AtomicLong a = new AtomicLong(0);
			for (int i = 1; i < 100; i++) {
				JsonArray array = new JsonArray();
				for (int j = 1000; j < 3000; j++) {
					array.add(RecordFactory.newInvoice(i * j));
				}
				app.caching().getCache(cacheName).put("list" + i, new JsonObject().put("entries", array)).onComplete(h -> {
					System.out.println("Record inserted -> " + (10 * 1000) + "/" + (a.getAndIncrement() * 1000));
				});
			}
		});

	}

}
