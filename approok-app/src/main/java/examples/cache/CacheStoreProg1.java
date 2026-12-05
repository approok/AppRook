package examples.cache;

import examples.ExampleTls;

import java.util.concurrent.atomic.AtomicLong;

import com.approok.app.ApplicationBuilder;
import com.approok.cache.CacheConfig;
import com.approok.cache.CacheGroup;
import com.approok.core.SslConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookApplication;
import com.approok.core.async.Handler;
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
import com.approok.core.worker.QueueWorker;
import com.approok.core.worker.QueueWorkerExecution;

import examples.cache.test.stress.RecordFactory;

/** Deploys the first cache store example node and initializes its named JSON cache. */
public class CacheStoreProg1 {

	/** Creates a cache store prog1 with default field values. */
	public CacheStoreProg1() {
	}

	/**
	 * Runs the cache store prog1 example with its configured inputs.
	 *
	 * @param args command-line arguments
	 */
	public static void main(String[] args) {

		SocketAddress localAddressComm = SocketAddress.inetSocketAddress(44801, "127.0.0.1");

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

	private static void createCache(AppRookApplication app) {

		app.caching().createOrGetCache(new CacheConfig<JsonObject>("cache-1")
				.setCacheMode(CacheMode.PARTITIONED)
				.setStoreGroup(CacheGroup.nodeName("cache-node-1")), hndrCrt -> {
					genData4(app, "cache-1");
					crateQW(app);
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

	private static void genData4(AppRookApplication app, String cacheName) {

		app.runOnContext(ac -> {

			JsonArray array = new JsonArray();
			array.add(new JsonObject().put("item_code", "408").put("name", "Example Widget"));
			array.add(new JsonObject().put("item_code", "100").put("name", "Example Bracket"));
			array.add(new JsonObject().put("item_code", "200").put("name", "Example Gear"));
			app.caching().getCache(cacheName).put("test", new JsonObject().put("averages", array))
					.onComplete(h -> {
					
					});

		});
	}

	private static void genData3(AppRookApplication app, String cacheName) {

		app.runOnContext(ac -> {

			AtomicLong a = new AtomicLong(0);
			for (int i = 1; i < 1000; i++) {
				JsonArray array = new JsonArray();
				for (int j = 1000; j < 3000; j++) {
					app.caching().getCache(cacheName).put(i * j, Json.encode(RecordFactory.newInvoice(i * j))).onComplete(h -> {
						System.out.println("Record inserted -> " + (10 * 1000) + "/" + (a.getAndIncrement()));
					});

				}

			}
		});

	}

	private static void showCacheData(AppRookApplication app, String cacheName) {
		app.periodic(ac -> {
			// System.out.println(app.caching().getCache(cacheName).getAll());
		}, 1000, 1000);
	}

	private static void crateQW(AppRookApplication app) {
		QueueWorker<TestQueueEntry> queueWorker;
		queueWorker = QueueWorker.create(app, "TEST", 3, 1000, 1000, true);

		queueWorker.build(hnbdlrBuild -> {
			hnbdlrBuild.setOnExecute(handlerExecute);
			queueWorker.exucute();

		});

	}

	static int i = 0;
	static Handler<QueueWorkerExecution<TestQueueEntry>> handlerExecute = new Handler<QueueWorkerExecution<TestQueueEntry>>() {

		@Override
		public void handle(QueueWorkerExecution<TestQueueEntry> event) {
			System.out.println("Processed a demo queue entry.");
				try {
				Thread.currentThread().sleep(10);
				event.release();
			} catch (InterruptedException e) {
				// TODO Auto-generated catch block
				e.printStackTrace();
			}

			event.finish();

		}
	};

}
