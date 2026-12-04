package examples;

import com.approok.core.SslConfig;
import com.approok.core.app.AppRookConfig;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.eventbus.EventBusConfig;
import com.approok.core.json.JsonObject;
import com.approok.core.security.AccessEntry;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.type.DiscoveryType;
import com.approok.web.HttpUtil;
import com.approok.web.app.RestAPIApplication;
import com.approok.web.config.HttpDiscoveryServerConfig;
import com.approok.web.config.HttpServerConfig;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;

/**
 * Demonstrates a REST application with embedded HTTP cluster discovery on the loopback interface.
 * Run without arguments and send {@code GET http://127.0.0.1:18080/health} to check startup.
 */
public class RestAPIProgHttpDisc {

	private static final String HOST = "127.0.0.1";
	private static final int DISCOVERY_PORT = 12021;
	private static final int COMMUNICATION_PORT = 14305;
	private static final int REST_PORT = 18080;

	/** Creates the example entry point. */
	public RestAPIProgHttpDisc() {
	}

	/**
	 * Starts one local AppRook node that serves discovery and a REST health endpoint without TLS.
	 *
	 * @param args pass {@code --load-test} to start the TLS event bus load example instead
	 */
	public static void main(String[] args) {
		

		AppRookConfig runtime = AppRookConfig.defaultConfig();
		runtime.setContextThreadCount(2);
		runtime.setWorkerThreadCount(2);

		HttpDiscoveryServerConfig discoveryServer = new HttpDiscoveryServerConfig().setHost(HOST)
				.setPort(DISCOVERY_PORT);
		discoveryServer.setWorkerThreads(2);
		CommunicationSpiConfig communication = new CommunicationSpiConfig(
				SocketAddress.inetSocketAddress(COMMUNICATION_PORT, HOST));
		communication.getServerConfig().setWorkerThreads(2);
		ClusterConfig cluster = new ClusterConfig("approok-http-discovery-example");
		cluster.setSslConfiguration(new SslConfig().setSsl(false));
		cluster.setDiscoverySpiConfig(new DiscoveryConfig().setDiscoveryType(DiscoveryType.HTTP)
				.setHttpDiscoveryServerConfig(discoveryServer));
		cluster.setCommunicationSpiConfig(communication);

		HttpServerConfig endpoint = HttpServerConfig.of(HOST, REST_PORT);
		endpoint.setWorkerThreads(2);
		RestAPIApplication app = new RestAPIApplication("rest-http-discovery-example", runtime);
		app.setClusterConfig(cluster);
		app.setEventBusConfig(new EventBusConfig().withAccessEntry(AccessEntry.any()));
		app.setEndPointConfig(endpoint);

		app.deploy(deployed -> {
			if (deployed.failed()) {
				System.err.println("Could not start the REST discovery example.");
				deployed.cause().printStackTrace(System.err);
				System.exit(1);
				return;
			}
			var health = app.getRouter().route("health", "/health", HttpMethod.GET);
			health.handler(context -> HttpUtil.endResponse(context.response(), HttpResponseStatus.OK,
					new JsonObject().put("status", "ok")));
			health.whenApplied().onSuccess(ignored -> System.out.printf("GET http://%s:%d/health%n", HOST, REST_PORT))
					.onFailure(cause -> {
						cause.printStackTrace(System.err);
						System.exit(1);
					});
		});
	}

}
