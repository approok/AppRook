package examples.cache;

import examples.ExampleTls;

import static com.approok.cache.query.expr.Q.val;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import com.approok.app.ApplicationBuilder;
import com.approok.cache.query.expr.CacheQuery;
import com.approok.cache.query.expr.Q;
import com.approok.cache.query.model.SortDir;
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

/** Runs queries against the cache initialized by the companion store nodes. */
public class TestCacheQueryNode {

	/** Creates a test cache query node with default field values. */
	public TestCacheQueryNode() {
	}

	private static final String CLUSTER_NAME = "wilabs-cluster";
	private static final String NODE_NAME = "test-cache-query";
	private static final String CACHE_NAME = "test-cache";

	/**
	 * Runs the test cache query node example with its configured inputs.
	 *
	 * @param args command-line arguments
	 */
	public static void main(String[] args) {
		SocketAddress localAddressComm = SocketAddress.inetSocketAddress(44903, "127.0.0.1");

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
						startPeriodicQueries(handlerDeploy.result());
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

	private static void startPeriodicQueries(AppRookApplication app) {
		AtomicInteger idx = new AtomicInteger();
		List<CacheQuery> queries = List.of(
				val("customer.age").gte(18).end(),
				val("orders[].id").eq("G2").endPruned("orders"),
				val("customer.name").like("Example Customer%").end(),
				CacheQuery.all().orderBy(Q.orderBy("customer.age", SortDir.ASC)).limit(2));

		app.periodic(timerId -> {
			CacheQuery q = queries.get(Math.floorMod(idx.getAndIncrement(), queries.size()));
			long start = System.currentTimeMillis();

			app.caching().getCache(CACHE_NAME).query(q, h -> {
				long took = System.currentTimeMillis() - start;
				if (h.failed()) {
					System.out.println("[" + NODE_NAME + "] Query failed in " + took + "ms -> " + q);
					h.cause().printStackTrace();
					return;
				}

				var res = h.result();
				System.out.println("[" + NODE_NAME + "] Query ok in " + took + "ms; returned=" + res.getReturned());
				try {
					res.getEntries().stream().limit(3).forEach(e -> {
						Object key = e.getKey();
						Object valObj = e.getValue();
						if (valObj instanceof JsonObject jo) {
							System.out.println("  key=" + key + " customer=" + jo.getJsonObject("customer"));
						} else {
							System.out.println("  key=" + key + " value=" + valObj);
						}
					});
				} catch (Exception ex) {
					ex.printStackTrace();
				}
			});
		}, 2000, 5000);
	}
}
