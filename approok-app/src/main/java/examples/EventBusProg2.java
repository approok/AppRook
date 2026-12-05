package examples;

import java.util.Arrays;

import com.approok.app.ApplicationBuilder;
import com.approok.core.SslConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookApplication;
import com.approok.core.async.Handler;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.eventbus.EventBusConfig;
import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.json.JsonObject;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.security.AccessEntry;
import com.approok.core.socket.ClusterMessageReceiver;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.type.QueueCapacityMode;

/**
 * Sends request/reply and published messages to the shared event bus address used by the companion examples.
 */
public class EventBusProg2 {

	/** Creates an event bus prog2 with default field values. */
	public EventBusProg2() {
	}

	/**
	 * Runs the event bus prog2 example with its configured inputs.
	 *
	 * @param args command-line arguments
	 */
	public static void main(String[] args) {

		SocketAddress localAddressDiscovery = SocketAddress.inetSocketAddress(44602, "127.0.0.1");
		SocketAddress localAddressComm = SocketAddress.inetSocketAddress(44302, "127.0.0.1");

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
		eventBusConfig.setTimeout(20000);
		eventBusConfig.setQueueSizeMode(QueueCapacityMode.ACCEPT_NEW);
		eventBusConfig.setRequestQueueSize(10);
		eventBusConfig.withAccessEntry(AccessEntry.any());

		ApplicationBuilder.standart().setCluster(true)
		.name("event-bus-2").setEventBusConfig(eventBusConfig)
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

	private static void testEventBus(AppRookApplication result) {
		result.messaging().setClusterMessageReceiver(new ClusterMessageReceiver() {
			@Override
			public void messageReceived(AbstractInteractMessage message) {
				System.out.println("Event bus example received a message.");
			}
		});
		
		
		
		JsonObject object = new JsonObject().put("col1", "val1").put("col2", 2);

		result.periodic(h -> {
			result.eventBus().request("test-consumer", object, replyHandler);
		}, 1000, 1000);
		
		result.periodic(h -> {
			result.eventBus().publish("test-consumer", object);
		}, 1000, 1000);
	}

	/** Reply handler. */
	public static Handler<EventBusMessage> replyHandler = new Handler<EventBusMessage>() {

		@Override
		public void handle(EventBusMessage h) {
			if (h.succeeded()) {
				System.out.println("Event bus example received a reply.");
				// h.replySuccess("test re-reply"); // Test for terminated message (Must be
				// cause the runtime exception)
			} else {
				h.cause().printStackTrace();
			}

		}
	};;
}
