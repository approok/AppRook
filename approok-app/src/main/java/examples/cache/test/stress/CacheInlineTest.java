package examples.cache.test.stress;

import examples.ExampleTls;


import static com.approok.cache.query.expr.Q.*;


import com.approok.app.ApplicationBuilder;
import com.approok.cache.AppRookCache;
import com.approok.cache.CacheConfig;
import com.approok.cache.CacheGroup;
import com.approok.cache.query.eval.CacheQueryEvaluator;
import com.approok.cache.query.eval.EvalResult;
import com.approok.cache.query.expr.CacheQuery;
import com.approok.core.SslConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookApplication;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.eventbus.EventBusConfig;
import com.approok.core.json.Json;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.security.AccessEntry;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.type.CacheMode;
import com.approok.core.type.DiscoveryType;
import com.approok.core.type.QueueCapacityMode;

/** Runs an inline cache workload using generated invoice-shaped records. */
public class CacheInlineTest {

	/** Creates the entry point for the inline cache workload. */
	public CacheInlineTest() {
	}

	/**
	 * Runs the cache inline test example with its configured inputs.
	 *
	 * @param args command-line arguments
	 */
	public static void main(String[] args) {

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
						new DiscoveryConfig()
								.setDiscoveryType(DiscoveryType.HTTP).setDiscoveryServerAddress("https://localhost:2021/dsc/"))
				.setCommunicationSpiConfig((CommunicationSpiConfig) new CommunicationSpiConfig(localAddressComm)
						.setReconnectAttempts(3).setReconnectInterval(1000).setMessageResponseTimeout(5000)
						.setReceiveBufferSize(1000000).setSendBufferSize(1000000));

		EventBusConfig eventBusConfig = new EventBusConfig();
		eventBusConfig.withAccessEntry(AccessEntry.any());
		eventBusConfig.setQueueSizeMode(QueueCapacityMode.ACCEPT_NEW);
		eventBusConfig.setRequestQueueSize(10);
		ApplicationBuilder.standart().setCluster(true).name("cache-node-store").setEventBusConfig(eventBusConfig)
				.setClusterConfig(clusterConfig).build(EventBusApplication.class, handler -> {
					if (handler.succeeded()) {
						handler.result().<AppRookApplication>deploy(handlerDeploy -> {
							if (handlerDeploy.succeeded()) {

								createCache(handlerDeploy.result());

							} else {
								handlerDeploy.cause().printStackTrace();
							}
						});
					}
				});

	}

	private static void createCache(AppRookApplication app) {

		app.caching().createOrGetCache(new CacheConfig<JsonObject>(StressTestConfig.CACHE_NAME)
				.setCacheMode(CacheMode.PARTITIONED)
				.setStoreGroup(CacheGroup.nodeName("cache-node-store")), hndrCrt -> {

					genData1(app, StressTestConfig.CACHE_NAME);

				});

	}

	private static void genData1(AppRookApplication app, String string) {
		try {

			AppRookCache<Object> cache = app.caching().cache(StressTestConfig.CACHE_NAME);
			 cache.put(100, new JsonObject()
		                .put("customer", new JsonObject()
		                        .put("id", "C-100")
		                        .put("name", "Example Customer B")
		                        .put("age", 34))
		                .put("orders", new JsonArray()
		                        .add(new JsonObject().put("id", "O1").put("total", 150.0))
		                        .add(new JsonObject().put("id", "O2").put("total", 90.0)))
		                .put("meta", new JsonObject().put("deleted", null))
		        );

		        cache.put(101, new JsonObject()
		                .put("customer", new JsonObject()
		                        .put("id", "C-101")
		                        .put("name", "Example Customer C")
		                        .put("age", 17))
		                .put("orders", new JsonArray()) // empty
		                .put("meta", new JsonObject())
		        );

		        cache.put(102, new JsonObject()
		                .put("customer", new JsonObject()
		                        .put("id", "C-102")
		                        .put("name", "Example Customer A")
		                        .put("age", 29))
		                .put("orders", new JsonArray()
		                        .add(new JsonObject().put("id", "G1").put("total", 100.0))
		                        .add(new JsonObject().put("id", "G1").put("total", 200.0))
		                        .add(new JsonObject().put("id", "G2").put("total", 300.0)))
		                .put("meta", new JsonObject())
		        );
		        
		        CacheQuery cq = key().eq(100).endPruned();
		        
		       /* CacheQuery cq = new CacheQuery()
		                .where(where)
		                .orderBy(List.of(
		                        new OrderBy(PathRef.parseValue("customer.age"), SortDir.DESC),
		                        new OrderBy(PathRef.parseValue("customer.name"), SortDir.ASC)
		                ))
		                .limit(2)
		                .offset(0);*/
		        
		        System.out.println("Query (sql-ish): " + cq);
		        
		        String json = Json.encode(cq);
		        Json.decodeValue(Buffer.buffer(json), CacheQuery.class);
		        
		        CacheQueryEvaluator<Object> evaluator = CacheQueryEvaluator.newInstance();
		        CacheQuery fromWire = Json.decodeValue(json, CacheQuery.class);
		        
		        EvalResult<Object> result = evaluator.evaluate(cache.store(), fromWire);
		        
		        System.out.println("\nResult entries:");

		        System.out.println(result.getEntries().getFirst().getValue());
		        
		       result = evaluator.evaluate(cache.store(), 
		    		   val("orders[].total")
		    	        .gt(0)
		    	        .endPruned("orders")
		    	        .maxBy("orders[].total"));
		        
		        System.out.println("\nResult entries:");

		        System.out.println(result.getEntries());
		        
		} catch (Exception e) {
			e.printStackTrace();
		}

	}

}
