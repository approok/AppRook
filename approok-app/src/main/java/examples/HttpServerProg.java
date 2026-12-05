package examples;

import java.util.Arrays;

import com.approok.app.ApplicationBuilder;
import com.approok.core.SslConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookApplication;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.eventbus.EventBusConfig;
import com.approok.core.security.AccessEntry;
import com.approok.core.tls.JksConfig;
import com.approok.core.tls.SSLEngineConfig;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.web.HttpUtil;
import com.approok.web.config.HttpServerConfig;
import com.approok.web.http.HttpServer;
import com.approok.web.http.route.HttpRouter;

import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.ssl.ClientAuth;

/**
 * Constructs an HTTP server with programmatic endpoint configuration and registers handlers before listening.
 */
public class HttpServerProg {

	/** Creates a HTTP server prog with default field values. */
	public HttpServerProg() {
	}

	/**
	 * Runs the HTTP server prog example with its configured inputs.
	 *
	 * @param args command-line arguments
	 */
	public static void main(String[] args) {

		SocketAddress localAddressDiscovery = SocketAddress.inetSocketAddress(44605, "127.0.0.1");
		SocketAddress localAddressComm = SocketAddress.inetSocketAddress(44305, "127.0.0.1");

		ClusterConfig clusterConfig = new ClusterConfig("approok-example");

		SslConfig sslConfiguration = new SslConfig().setSsl(true);

		sslConfiguration.setKeyStoreFilePath(ExampleTls.keyStore()).setKeyStorePassword(ExampleTls.password())
				.setTrustStoreFilePath(ExampleTls.keyStore()).setTrustStorePassword(ExampleTls.password())
				.setKeyStoreAlias(ExampleTls.ALIAS);
		sslConfiguration.setKeyStoreType("JKS");
		sslConfiguration.setTrustStoreType("JKS");
		clusterConfig.setSslConfiguration(sslConfiguration);

		clusterConfig
				.setDiscoverySpiConfig(new DiscoveryConfig(localAddressDiscovery)
						.setIps(Arrays.asList("127.0.0.1:44600..44610")).setLocalAddress(localAddressDiscovery))
				.setCommunicationSpiConfig((CommunicationSpiConfig) new CommunicationSpiConfig(localAddressComm)
						.setMessageResponseTimeout(5000).setReceiveBufferSize(100000).setSendBufferSize(100000));

		EventBusConfig eventBusConfig = new EventBusConfig();
		eventBusConfig.withAccessEntry(AccessEntry.any());

		ApplicationBuilder.standart().setCluster(false).name("t5").setEventBusConfig(eventBusConfig)
				.setClusterConfig(null).build(EventBusApplication.class, handler -> {
					if (handler.succeeded()) {
						handler.result().<AppRookApplication>deploy(handlerDeploy -> {
							if (handlerDeploy.succeeded()) {
								testHttpServer(handlerDeploy.result());
							} else {
								handlerDeploy.cause().printStackTrace();
							}
						});
					}
				});
	}

	private static void testHttpServer(AppRookApplication result) {
		
		HttpServerConfig endPointConfig =new HttpServerConfig().setHost("127.0.0.1").setPort(8080).setRootPath("app").withAccessEntry(AccessEntry.any());
		
		endPointConfig.setKeyStoreConfig(new JksConfig().setKeySotoreFile(ExampleTls.keyStore()).setPassword(ExampleTls.password()));
		endPointConfig.setTrustStoreConfig(new JksConfig().setKeySotoreFile(ExampleTls.keyStore()).setPassword(ExampleTls.password()));
		endPointConfig.setClientAuth(ClientAuth.NONE);
		endPointConfig.setSslEngineConfig(SSLEngineConfig.JDK_SSL_ENGINE_CONFIG);
		endPointConfig.setSsl(false);
		
		
		HttpServer httpServer = new HttpServer(result, endPointConfig);
		HttpRouter httpRouter = new HttpRouter(result);


		
		httpRouter.route("test", "/call", "*", HttpMethod.GET).handler(h -> {
			System.out.println("call");
			h.response().write(Buffer.buffer(" - call-1"));
			h.next();
		});
		
		httpRouter.route("test", "/file", "*", HttpMethod.GET).handler(h -> {
			h.response().write(Buffer.buffer(" - file-1"));
			h.next();
		});
		
		httpRouter.route("test", "/pub", "*", HttpMethod.GET).handler(h -> {
			System.out.println("pup");
			h.response().write(Buffer.buffer(" - pub-1"));
			h.next();
		});
		
		httpRouter.route(HttpMethod.POST, "/call/c1").handler(h -> {
			h.next();
		});

		httpRouter.route(HttpMethod.POST, "/call/c1/f1").handler(h -> {
			System.out.println("HTTP example received a request.");
			HttpUtil.endResponse(h.response(), HttpResponseStatus.OK, " - tune-3");
		});
		
		httpRouter.route(HttpMethod.POST, "/pup/c1").handler(h -> {
			h.next();
		});

		httpRouter.route(HttpMethod.POST, "/pup/c1/f1").handler(h -> {
			System.out.println("HTTP example received a request.");
			HttpUtil.endResponse(h.response(), HttpResponseStatus.OK, " - tune-3");
		});
		

		httpServer.requestHandler(httpRouter);

		httpServer.listen(h -> {
			System.out.println("Http Server Started");
	
		});
		
		

	}

}
