package examples;

import java.nio.file.Path;
import java.util.List;

import com.approok.core.SslConfig;
import com.approok.core.app.AppRookApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.eventbus.EventBusConfig;
import com.approok.core.log.EventBusLogOutputConfig;
import com.approok.core.log.EventBusLogOutputProvider;
import com.approok.core.log.FileLogOutputProvider;
import com.approok.core.log.Logger;
import com.approok.core.security.AccessEntry;
import com.approok.core.tls.JksConfig;
import com.approok.core.tls.SSLEngineConfig;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.log.LoggerApplication;
import com.approok.log.config.LoggerConfig;
import com.approok.provider.mongodb.MongoDbConnectionOptions;
import com.approok.web.config.HttpSecurityConfig;
import com.approok.web.config.HttpServerConfig;

import io.netty.handler.ssl.ClientAuth;

/**
 * Demonstrates deployment of a logging application and publication through an event bus log
 * output provider. Running it requires the configured cluster and local TLS resources.
 */
public class LoggerProg {

	/** Creates a logger prog with default field values. */
	public LoggerProg() {
	}

	/**
	 * Builds the example runtime and deploys the logger.
	 *
	 * @param args command-line arguments, which are ignored
	 */
	public static void main(String[] args) {

		SocketAddress localAddressDiscovery = SocketAddress.inetSocketAddress(44605, "127.0.0.1");
		SocketAddress localAddressComm = SocketAddress.inetSocketAddress(44305, "127.0.0.1");

		ClusterConfig clusterConfig = new ClusterConfig("approok-example");

		Path keyStorePath = Path.of("resources", "certs", "example-tls.jks");
		String keyStorePassword = System.getenv("APPROOK_EXAMPLE_TLS_PASSWORD");
		if (keyStorePassword == null) {
			keyStorePassword = java.util.Objects.requireNonNull(System.getenv("WILABS_SECRET"),
					"Set APPROOK_EXAMPLE_TLS_PASSWORD for the example keystore");
		}

		SslConfig sslConfiguration = new SslConfig().setSsl(true);

		sslConfiguration.setKeyStoreFilePath(keyStorePath).setKeyStorePassword(keyStorePassword)
				.setTrustStoreFilePath(keyStorePath).setTrustStorePassword(keyStorePassword)
				.setKeyStoreAlias("approok-example");
		sslConfiguration.setKeyStoreType("JKS");
		sslConfiguration.setTrustStoreType("JKS");
		clusterConfig.setSslConfiguration(sslConfiguration);

		clusterConfig
				.setDiscoverySpiConfig(new DiscoveryConfig(localAddressDiscovery)
						.setIps(List.of("127.0.0.1:44600..44610")).setLocalAddress(localAddressDiscovery))
				.setCommunicationSpiConfig((CommunicationSpiConfig) new CommunicationSpiConfig(localAddressComm)
						.setMessageResponseTimeout(5000).setReceiveBufferSize(100000).setSendBufferSize(100000));

		EventBusConfig eventBusConfig = new EventBusConfig();
		eventBusConfig.withAccessEntry(AccessEntry.any());

		HttpServerConfig endPointConfig = new HttpServerConfig().setPort(43301)
				.withHttpSecurityConfig(new HttpSecurityConfig())
				.withAccessEntry(AccessEntry.host("127.0.0.1"));
		endPointConfig.setKeyStoreConfig(
				new JksConfig().setKeySotoreFile(keyStorePath).setPassword(keyStorePassword));
		endPointConfig.setTrustStoreConfig(
				new JksConfig().setKeySotoreFile(keyStorePath).setPassword(keyStorePassword));
		// endPointConfig.setSsl(true);
		endPointConfig.setClientAuth(ClientAuth.NONE);
		endPointConfig.setSslEngineConfig(SSLEngineConfig.JDK_SSL_ENGINE_CONFIG);

		LoggerApplication loggerApplication = new LoggerApplication("test", AppRookConfig.defaultConfig());
		loggerApplication.setClusterConfig(clusterConfig);

		loggerApplication.setEndPointConfig(endPointConfig);

		LoggerConfig loggerConfiguration = new LoggerConfig().setAnnounceAddress("example.logs").setCachedLogCount(5)
				.setPushBatchSize(5);
		MongoDbConnectionOptions mongoDbConnectionOptions = new MongoDbConnectionOptions().addHost("127.0.0.1:27017",
				null, null);
		mongoDbConnectionOptions.setDatabase("testlog");

		 loggerConfiguration.setDataProviderConnectionOptions(mongoDbConnectionOptions);
		loggerApplication.setLoggerConfig(loggerConfiguration);

		loggerApplication.deploy(hndlrDeploy -> {
			generateLogs(loggerApplication);

		});

	}

	private static void generateLogs(AppRookApplication result) {
		EventBusLogOutputConfig eventBusLogOutputConfig = new EventBusLogOutputConfig();
		eventBusLogOutputConfig.setLogAnnounceAddress("example.logs");

		Logger v1 = Logger.create()
				.addLogOutputProvider(new EventBusLogOutputProvider(result, eventBusLogOutputConfig))
				.addLogOutputProvider(FileLogOutputProvider.defaultFileLogOutputProvider(false));

		result.periodic(run -> {

			v1.error("test");
		}, 0, 1000);

	}

}
