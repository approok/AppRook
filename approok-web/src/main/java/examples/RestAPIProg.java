package examples;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.approok.core.SslConfig;
import com.approok.core.app.AppRookConfig;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.eventbus.EventBusConfig;
import com.approok.core.security.AccessEntry;
import com.approok.core.tls.JksConfig;
import com.approok.core.tls.SSLEngineConfig;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.web.app.RestAPIApplication;
import com.approok.web.config.HttpSecurityConfig;
import com.approok.web.config.HttpServerConfig;

import io.netty.handler.ssl.ClientAuth;

/** Programmatic REST application example that attaches a controller and starts the HTTP service. */
public class RestAPIProg {

	/** Creates a rest API prog with default field values. */
	public RestAPIProg() {
	}

	/**
	 * Runs the rest API prog example with its configured inputs.
	 *
	 * @param args command-line arguments
	 */
	public static void main(String[] args) {
		SocketAddress localAddressDiscovery = SocketAddress.inetSocketAddress(44606, "127.0.0.1");
		SocketAddress localAddressComm = SocketAddress.inetSocketAddress(44306, "127.0.0.1");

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

		Map<String, List<String>> authHeaders = new HashMap<String, List<String>>();
		String exampleToken = System.getenv("APPROOK_EXAMPLE_HTTP_TOKEN");
		if (exampleToken == null) {
			exampleToken = java.util.Objects.requireNonNull(System.getenv("WILABS_API_KEY"),
					"Set APPROOK_EXAMPLE_HTTP_TOKEN for the example HTTP endpoint");
		}
		authHeaders.put("API_KEY", List.of(exampleToken));

		HttpServerConfig endPointConfig = new HttpServerConfig().setPort(43306).withHttpSecurityConfig(new HttpSecurityConfig().setAuthHeaders(authHeaders))
				.withAccessEntry(AccessEntry.host("127.0.0.1"));
		endPointConfig.setKeyStoreConfig(
				new JksConfig().setKeySotoreFile(keyStorePath).setPassword(keyStorePassword));
		endPointConfig.setTrustStoreConfig(
				new JksConfig().setKeySotoreFile(keyStorePath).setPassword(keyStorePassword));
		// endPointConfig.setSsl(true);
		endPointConfig.setClientAuth(ClientAuth.NONE);
		endPointConfig.setDefaultFileUploadDir(Path.of("uploaded_files"));
		endPointConfig.setSslEngineConfig(SSLEngineConfig.JDK_SSL_ENGINE_CONFIG);

		RestAPIApplication restAPIApplication = new RestAPIApplication("test", AppRookConfig.defaultConfig());
		restAPIApplication.setEndPointConfig(endPointConfig);
		restAPIApplication.setClusterConfig(clusterConfig);

		restAPIApplication.deploy(hndlrDeploy -> {
			((RestAPIApplication) hndlrDeploy.result()).addRestController(new TestController());
		});

	}

}
