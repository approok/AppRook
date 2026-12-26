package com.approok.app;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import com.approok.auth.AuthApplication;
import com.approok.auth.OAuthAuthorizationServerApplication;
import com.approok.auth.OAuthConnectionsApplication;
import com.approok.core.Arguments;
import com.approok.core.SslConfig;
import com.approok.core.app.AppRookConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.SecurityProfile;
import com.approok.core.app.WiApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.eventbus.EventBusConfig;
import com.approok.core.json.Json;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonDecodeException;
import com.approok.core.json.JsonEncodeException;
import com.approok.core.json.JsonObject;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonToken;
import com.approok.core.lang.FileLangProvider;
import com.approok.core.lang.FileLangProviderConfig;
import com.approok.core.lang.LangProvider;
import com.approok.core.log.ConsoleLogOutputProvider;
import com.approok.core.log.EventBusLogOutputConfig;
import com.approok.core.log.EventBusLogOutputProvider;
import com.approok.core.log.FileLogOutputConfig;
import com.approok.core.log.FileLogOutputProvider;
import com.approok.core.log.LogOutputProvider;
import com.approok.core.log.Logger;
import com.approok.core.telemetry.TelemetryConfig;
import com.approok.core.telemetry.TraceContext;
import com.approok.core.telemetry.WiTelemetryConfig;
import com.approok.core.tls.JksConfig;
import com.approok.core.tls.KeyStoreConfig;
import com.approok.core.tls.PfxConfig;
import com.approok.core.type.AuthType;
import com.approok.core.type.DiscoveryType;
import com.approok.core.type.NodeType;
import com.approok.core.utils.FileUtil;
import com.approok.log.LoggerApplication;
import com.approok.log.LoggerUser;
import com.approok.log.LoggerUserRepository;
import com.approok.log.config.LoggerConfig;
import com.approok.management.ManagementApplication;
import com.approok.management.ManagementConfig;
import com.approok.mqtt.broker.MqttBrokerApplication;
import com.approok.mqtt.broker.MqttBrokerConfig;
import com.approok.observability.PrometheusMetricsProvider;
import com.approok.observability.OpenTelemetryTracingProvider;
import com.approok.observability.HealthCheckProvider;
import com.approok.security.AuthOptions;
import com.approok.security.BasicAuthProvider;
import com.approok.security.CipherOptions;
import com.approok.security.user.User;
import com.approok.web.app.GatewayApplication;
import com.approok.web.app.AbstractWebApplication;
import com.approok.web.app.RestAPIApplication;
import com.approok.web.config.GatewayConfig;
import com.approok.web.config.HttpDiscoveryServerConfig;
import com.approok.web.config.HttpServerConfig;
import com.approok.web.log.WebLogOutputConfig;
import com.approok.web.log.WebLogOutputProvider;

import io.netty.util.internal.ThreadExecutorMap;

/**
 * Loads launch arguments and configuration, creates the configured runtime type, then dispatches
 * lifecycle hooks. Use {@link AbstractApplication#init(Class, String[])} for ordinary launches.
 * Ordinary runtime settings come from the first present key in this order: {@code appRookConfig},
 * {@code AppRookConfig}, {@code wiLabsConfig}, {@code WiLabsConfig}. Explicit security profile
 * selections across these sections and the environment must agree.
 */
public class ApplicationInitializer {

	private static final List<String> RUNTIME_CONFIG_KEYS =
			List.of("appRookConfig", "AppRookConfig", "wiLabsConfig", "WiLabsConfig");
	private static final String SECURITY_PROFILE = "securityProfile";

	private AbstractApplication application;

	private List<String> params;

	private JsonObject config;

	private Handler<AsyncResult<JsonObject>> initHandler;

	private ManagementConfig managementConfig;
	private final List<FileLogOutputProvider> configuredJsonLogOutputs = new ArrayList<>();
	private boolean startupCompleted;
	private volatile boolean startupCancelled;
	private Runnable startupTracing;
	private JsonObject metricsConfig;
	private JsonObject healthConfig;

	/**
	 * Creates an initializer without arguments or a lifecycle wrapper. Set both before invoking
	 * {@link #init()}.
	 */
	public ApplicationInitializer() {

	}

	/**
	 * Creates an initializer retaining the lifecycle wrapper and an array-backed view of the argument list.
	 *
	 * @param args non-null command-line arguments
	 * @param application lifecycle wrapper to configure and deploy
	 */
	public ApplicationInitializer(String[] args, AbstractApplication application) {
		try {
			setParams(Arrays.asList(args));
			setApplication(application);
		} catch (Exception e) {
			e.printStackTrace();
		}

	}

	/**
	 * Loads the configured file when requested, assigns the expanded settings to the wrapper and
	 * invokes its before-build hook. Initialization exceptions are printed to standard error.
	 */
	public void init() {
		try {
			initConfig();
			getApplication().setConfig(getConfig());
			application.beforeBuild(getConfig());
		} catch (Exception e) {
			e.printStackTrace();
		}

	}

	/**
	 * Constructs the runtime selected by the configuration's {@code type} field. Invokes the
	 * wrapper's built hook on success or reports a construction failure to its error hook.
	 */
	@SuppressWarnings("unchecked")
	void build() {

		try {
			Objects.requireNonNull((getConfig().getString("name") == "" ? null : getConfig().getString("name")),
					"name can not be null");

			AppRookConfig runtimeConfig = readRuntimeConfig();
			if (getConfig().containsKey("wiTelemetryConfig")) {
				JsonObject legacy = getConfig().getJsonObject("wiTelemetryConfig");
				if (legacy == null) throw new IllegalArgumentException("wiTelemetryConfig must be an object");
				runtimeConfig.setWiTelemetryConfig(Json.decodeValue(legacy.encode(), WiTelemetryConfig.class));
			}
			if (getConfig().containsKey("telemetryConfig")) {
				if (runtimeConfig.getTelemetryConfig() != null) {
					throw new IllegalArgumentException("Specify telemetryConfig once, at the root or inside the runtime configuration");
				}
				Object section = getConfig().getValue("telemetryConfig");
				if (!(section instanceof JsonObject) && !(section instanceof Map<?, ?>)) {
					throw new IllegalArgumentException("telemetryConfig must be an object");
				}
				runtimeConfig.setTelemetryConfig(TelemetryConfig.of(getConfig().getJsonObject("telemetryConfig")));
			}
			metricsConfig = configuredOutput("metricsConfig");
			healthConfig = configuredOutput("healthConfig");

			ClusterConfig clusterConfig = null;
			if (getConfig().containsKey("clusterConfig")) {
				JsonObject jsonClusterConfig = getConfig().getJsonObject("clusterConfig");
				clusterConfig = ClusterConfig.of(jsonClusterConfig);
				var discovery = jsonClusterConfig.getJsonObject("discoverySpiConfig");
				if (discovery != null) {
					var server = discovery.getJsonObject("httpDiscoveryServerConfig");
					if (server != null) {
						clusterConfig.getDiscoverySpiConfig().setHttpDiscoveryServerConfig(
								Json.decodeValue(server.encode(), HttpDiscoveryServerConfig.class));
					}
					configureDiscoveryTrust(clusterConfig);
				}
			}

			boolean clustered = clusterConfig != null;

			NodeType appType = NodeType.of(getApplication().getConfig().getString("type"));
			EventBusConfig eventBusConfig = appType == NodeType.MqttBrokerApp && !getConfig().containsKey("eventBusConfig")
					? EventBusConfig.defaultConfig() : EventBusConfig.of(getConfig().getJsonObject("eventBusConfig"));

			if (getConfig().containsKey("managementConfig")) {
				managementConfig = Json.decodeValue(getConfig().getJsonObject("managementConfig").toString(),
						ManagementConfig.class);
			}

			LangProvider langProvider = null;
			if (getConfig().containsKey("langProviderConfig")) {
				JsonObject langProviderConfig = getConfig().getJsonObject("langProviderConfig");
				if (langProviderConfig.containsKey("FILE")) {
					FileLangProviderConfig config = Json.decodeValue(
							langProviderConfig.getJsonObject("FILE").toString(), FileLangProviderConfig.class);
					langProvider = new FileLangProvider(config);
					if (getConfig().containsKey("lang")) {
						langProvider.locale(Locale.forLanguageTag(getConfig().getString("lang")));
					} else {
						langProvider.locale(Locale.getDefault());
					}
				}
			} else {
				langProvider = FileLangProvider.defaultFileLangProvider();
			}

			Logger logger = Logger.create();

			if (getConfig().getJsonObject("logger") == null
					|| getConfig().getJsonObject("logger").getJsonArray("providers") == null) {
				logger.addConsoleOutputProvider();
			} else {
				addLoggerProviders(this::createApplicationIndependentLogProvider, logger,
						getConfig().getJsonObject("logger"));
			}

			switch (appType) {

			case AuthApp: {

				Objects.requireNonNull(getConfig().getJsonObject("endPointConfig"),
						"endPointconfiguration can not be null for the HttpService type of Application");

				Objects.requireNonNull(getConfig().getJsonObject("authOptions"),
						"authOptions can not be null for the AuthService type of Application");

				AuthOptions authOptions = AuthOptions.of(getConfig().getJsonObject("authOptions"));

				CipherOptions cipherOptions = getConfig().getJsonObject("cipherOptions") != null
						? CipherOptions.of(getConfig().getJsonObject("cipherOptions"))
						: null;

				HttpServerConfig endPointConfig = HttpServerConfig.of(getConfig().getJsonObject("endPointConfig"));

				if (endPointConfig.isSsl()) {
					Objects.requireNonNull(endPointConfig.getSslConfiguration(),
							"Is ssl is open in Endpoint Configuration, Ssl Configuration can not be null! ");
				}

				Arguments.check(endPointConfig.getRootPath().startsWith("/"), "The rootPath must be starts with '/'");

				ApplicationBuilder.standart().setAppRookConfig(runtimeConfig).setCluster(clustered)
						.name(getConfig().getString("name")).setClusterConfig(clusterConfig).setEventBusConfig(eventBusConfig)
						.withEndpointConfig(endPointConfig).setCipherOptions(cipherOptions).setAuthOptions(authOptions)
						.setLogger(logger).setAppConfig(getConfig().getJsonObject("application"))
						.withLangProvider(langProvider).build(AuthApplication.class, handlerBuild -> {
							if (handlerBuild.succeeded()) {
								getApplication().setApplication(handlerBuild.result());
								getApplication().built(handlerBuild.result());

							} else {
								reportStartupFailure(handlerBuild.cause());
							}

						});

				break;
			}

			case EventBusApp, MqttBrokerApp: {
				var builder = ApplicationBuilder.standart().setAppRookConfig(runtimeConfig).setCluster(clustered)
						.name(getConfig().getString("name"))
						.setClusterConfig(clusterConfig).setEventBusConfig(eventBusConfig).setLogger(logger)
						.setAppConfig(getConfig().getJsonObject("application")).withLangProvider(langProvider);
				Class<? extends EventBusApplication> runtimeType = EventBusApplication.class;
				if (appType == NodeType.MqttBrokerApp) {
					runtimeType = MqttBrokerApplication.class;
					if (getConfig().containsKey("mqttBrokerConfig")) {
						var section = getConfig().getValue("mqttBrokerConfig");
						if (!(section instanceof JsonObject) && !(section instanceof Map<?, ?>)) {
							throw new IllegalArgumentException("mqttBrokerConfig must be an object");
						}
						builder.setMqttBrokerConfig(MqttBrokerConfig.of(getConfig().getJsonObject("mqttBrokerConfig")));
					}
				}
				builder.build(runtimeType, handlerBuild -> {
					if (handlerBuild.succeeded()) {
						getApplication().setApplication(handlerBuild.result());
						getApplication().built(handlerBuild.result());
					} else {
						reportStartupFailure(handlerBuild.cause());
					}
				});

				break;
			}
			case GatewayApp: {
				Objects.requireNonNull(getConfig().getJsonObject("endPointConfig"),
						"endPointconfiguration can not be null for the HttpService type of Application");
				GatewayConfig gatewayConfig = null;
				HttpServerConfig endPointConfig = HttpServerConfig.of(getConfig().getJsonObject("endPointConfig"));

				Arguments.check(endPointConfig.getRootPath().startsWith("/"), "The rootPath must be starts with '/'");
				if (endPointConfig.isSsl()) {
					Objects.requireNonNull(endPointConfig.getSslConfiguration(),
							"Is ssl is open in Endpoint Configuration, Ssl Configuration can not be null! ");
				}

				if (getConfig().containsKey("gatewayConfig")) {
					gatewayConfig =  Json.decodeValue(getConfig().getJsonObject("gatewayConfig").toString(),
							GatewayConfig.class);
				} else {
					gatewayConfig = GatewayConfig.getDefault();
				}

				ApplicationBuilder.standart().setAppRookConfig(runtimeConfig).setCluster(clustered)
						.name(getConfig().getString("name"))
						.setClusterConfig(clusterConfig)
						.setEventBusConfig(eventBusConfig)
						.withEndpointConfig(endPointConfig)
						.setGatewayConfig(gatewayConfig)
						.setLogger(logger)
						.setAppConfig(getConfig().getJsonObject("application")).withLangProvider(langProvider)
						.build(GatewayApplication.class, handlerBuild -> {
							if (handlerBuild.succeeded()) {
								getApplication().setApplication(handlerBuild.result());
								getApplication().built(handlerBuild.result());
							} else {
								reportStartupFailure(handlerBuild.cause());
							}

						});
				break;
			}
			case RestAPIApp, OAuthAuthorizationServerApp: {
				Objects.requireNonNull(getConfig().getJsonObject("endPointConfig"),
						"endPointconfiguration can not be null for the HttpService type of Application");

				HttpServerConfig endPointConfig = HttpServerConfig.of(getConfig().getJsonObject("endPointConfig"));
				Arguments.check(endPointConfig.getRootPath().startsWith("/"), "The rootPath must be starts with '/'");

				if (endPointConfig.isSsl()) {
					Objects.requireNonNull(endPointConfig.getSslConfiguration(),
							"Is ssl is open in Endpoint Configuration, Ssl Configuration can not be null! ");
				}

				JsonObject options = getConfig().getJsonObject("application");
				Class<? extends RestAPIApplication> runtimeType = RestAPIApplication.class;
				if (appType == NodeType.OAuthAuthorizationServerApp) {
					runtimeType = OAuthAuthorizationServerApplication.class;
			} else if (options != null && (options.containsKey("oauthConnections") || options.containsKey("oidcLogin"))) {
					runtimeType = OAuthConnectionsApplication.class;
				}
				ApplicationBuilder.standart().setAppRookConfig(runtimeConfig).setCluster(clustered)
						.name(getConfig().getString("name"))
						.setClusterConfig(clusterConfig).setEventBusConfig(eventBusConfig)
						.withEndpointConfig(endPointConfig).setLogger(logger)
						.setAppConfig(getConfig().getJsonObject("application")).withLangProvider(langProvider)
						.build(runtimeType, handlerBuild -> {
							if (handlerBuild.succeeded()) {
								if (handlerBuild.result() instanceof OAuthAuthorizationServerApplication oauth) {
									oauth.setOAuthAuthorizationServerConfig(getConfig().getJsonObject("oauthAuthorizationServer"));
								}
								getApplication().setApplication(handlerBuild.result());
								getApplication().built(handlerBuild.result());
							} else {
								reportStartupFailure(handlerBuild.cause());
							}
						});

				break;
			}
			case LoggingApp: {
				Arguments.checkIfNull(getConfig().getJsonObject("endPointConfig"),
						"endPointconfiguration can not be null for the HttpService type of Application");
				Arguments.checkIfNull(getConfig().getJsonObject("loggerConfig"),
						"loggerConfig can not be null for the LoggingApp type of Application");

				HttpServerConfig endPointConfig = HttpServerConfig.of(getConfig().getJsonObject("endPointConfig"));
				Arguments.check(endPointConfig.getRootPath().startsWith("/"), "The rootPath must be starts with '/'");

				if (endPointConfig.isSsl()) {
					Arguments.checkIfNull(endPointConfig.getSslConfiguration(),
							"Is ssl is open in Endpoint Configuration, Ssl Configuration can not be null! ");
				}

				LoggerConfig loggerConfig = LoggerConfig.of(getConfig().getJsonObject("loggerConfig"));

				ApplicationBuilder.standart().setAppRookConfig(runtimeConfig).setCluster(clustered)
						.name(getConfig().getString("name")).setClusterConfig(clusterConfig).setEventBusConfig(eventBusConfig)
						.withEndpointConfig(endPointConfig).withLoggerConfiguration(loggerConfig).setLogger(logger)
						.setAppConfig(getConfig().getJsonObject("application")).withLangProvider(langProvider)
						.build(LoggerApplication.class, handlerBuild -> {
							if (handlerBuild.succeeded()) {
								JsonObject rawUserRepository = getConfig().getJsonObject("loggerConfig")
										.getJsonObject("userRepository");
								LoggerUserRepository userRepository = null;
								if (rawUserRepository != null) {

									Arguments.checkInstance(rawUserRepository.getValue("users"), ArrayList.class,
											"'users' must be set as an array of objects in the userRepository ");

									JsonArray rawUsers = rawUserRepository.getJsonArray("users");

									userRepository = new LoggerUserRepository();

									userRepository.setUsers(new ArrayList<User>());

									for (Object oUser : rawUsers) {
										JsonObject jsonUser = JsonObject.fromMap((Map<String, Object>) oUser);
										LoggerUser loggerUser = new LoggerUser();
										loggerUser.initFromJson(jsonUser);
										userRepository.getUsers().add(loggerUser);
									}

									loggerConfig.setUserRepository(userRepository);
									handlerBuild.result().getEndPointConfig().getHttpSecurityConfig()
											.setAuthType(AuthType.BASIC);
									handlerBuild.result().setBasicAuthProvider(new BasicAuthProvider());
									handlerBuild.result().getBasicAuthProvider().setUserRepository(userRepository);
								}

								getApplication().setApplication(handlerBuild.result());
								getApplication().built(handlerBuild.result());
							} else {
								reportStartupFailure(handlerBuild.cause());
							}
						});
				break;
			}
			case ManagementApp: {
				Objects.requireNonNull(getConfig().getJsonObject("endPointConfig"),
						"endPointconfiguration can not be null for the HttpService type of Application");

				HttpServerConfig endPointConfig = HttpServerConfig.of(getConfig().getJsonObject("endPointConfig"));
				Arguments.check(endPointConfig.getRootPath().startsWith("/"), "The rootPath must be starts with '/'");

				if (endPointConfig.isSsl()) {
					Objects.requireNonNull(endPointConfig.getSslConfiguration(),
							"Is ssl is open in Endpoint Configuration, Ssl Configuration can not be null! ");
				}

				ApplicationBuilder.standart().setAppRookConfig(runtimeConfig).setCluster(clustered)
						.name(getConfig().getString("name"))
						.setClusterConfig(clusterConfig).setEventBusConfig(eventBusConfig)
						.withEndpointConfig(endPointConfig).setLogger(logger)
						.withManagementConfig(getManagementConfig())
						.setAppConfig(getConfig().getJsonObject("application")).withLangProvider(langProvider)
						.build(ManagementApplication.class, handlerBuild -> {
							if (handlerBuild.succeeded()) {
								getApplication().setApplication(handlerBuild.result());
								getApplication().built(handlerBuild.result());
							} else {
								reportStartupFailure(handlerBuild.cause());
							}
						});
				break;
			}
			default:
				if (!configuredJsonLogOutputs.isEmpty()) {
					reportStartupFailure(new IllegalArgumentException("Unsupported application type " + appType));
				}
				break;
			}

		} catch (Exception e) {
			reportStartupFailure(e);
			e.printStackTrace();
		}

	}

	private static void configureDiscoveryTrust(ClusterConfig cluster) {
		var discovery = cluster.getDiscoverySpiConfig();
		if (discovery.getDiscoveryType() != DiscoveryType.HTTP) return;
		var tls = cluster.getSslConfiguration();
		// Cluster TLS also selects peer authentication, later in TcpClusterStartup.
		if (!tls.isSsl() && !cluster.getCommunicationSpiConfig().isRequirePeerAuthentication()) return;

		// WiApplication populates this same SPI client before HTTP Discovery copies its settings.
		if (discovery.getHttpDiscoveryClientConfig() == null && tls.isSsl() && hasTrustInput(tls)) {
			discovery.setHttpDiscoveryClientConfig(discovery.getClientConfig());
		}
		if (!(discovery.getHttpDiscoveryServerConfig() instanceof HttpDiscoveryServerConfig listener)
				|| !listener.isSsl() || listener.getTrustStoreConfig() != null) return;

		// The listener has its own trust domain. Never substitute the cluster's trust store.
		var local = listener.getSslConfiguration();
		if (local == null || !hasTrustInput(local)) return;
		KeyStoreConfig trust;
		if ("JKS".equalsIgnoreCase(local.getTrustStoreType())) {
			trust = new JksConfig();
		} else if ("PKCS12".equalsIgnoreCase(local.getTrustStoreType())) {
			trust = new PfxConfig();
		} else {
			return;
		}
		trust.setKeySotoreFile(local.getTrustStoreFilePath()).setPassword(local.getTrustStorePassword());
		if (trust.getBuffer() != null) listener.setTrustStoreConfig(trust);
	}

	private static boolean hasTrustInput(SslConfig tls) {
		return tls.getTrustStoreFilePath() != null && tls.getTrustStorePassword() != null;
	}

	private AppRookConfig readRuntimeConfig() {
		JsonObject root = getConfig();
		JsonObject selected = null;
		String profileSource = null;
		SecurityProfile profile = null;
		for (String key : RUNTIME_CONFIG_KEYS) {
			if (!root.containsKey(key)) continue;
			Object rawSection = root.getValue(key);
			// Legacy lists merge ordinary settings, so inspect each profile declaration first.
			List<?> list = rawSection instanceof List<?> entries ? entries : null;
			SecurityProfile selection = list == null ? null : readListProfileSelection(key, list);
			JsonObject section;
			try {
				section = root.getJsonObject(key);
			} catch (JsonEncodeException invalidSection) {
				if (selected == null) throw new IllegalArgumentException(key + " must be an object");
				continue;
			}
			if (selected == null) {
				if (section == null) {
					throw new IllegalArgumentException(key + " must be an object");
				}
				selected = section;
			}
			if (list == null && section != null && section.containsKey(SECURITY_PROFILE)) {
				selection = readProfileSelection(key, section.getValue(SECURITY_PROFILE));
			}
			if (selection != null) {
				if (profile != null && profile != selection) {
					throw new IllegalArgumentException("Conflicting securityProfile selections in "
							+ profileSource + " and " + key);
				}
				if (profileSource == null) profileSource = key;
				profile = selection;
			}
		}
		if (profile != null) {
			selected = JsonObject.fromMap(selected.toMap()).put(SECURITY_PROFILE, profile.name());
		}
		AppRookConfig runtime = selected == null ? AppRookConfig.defaultConfig() : AppRookConfig.of(selected);
		runtime.getSecurityProfile();
		return runtime;
	}

	private SecurityProfile readListProfileSelection(String key, List<?> entries) {
		SecurityProfile profile = null;
		for (Object entry : entries) {
			if (entry instanceof Map<?, ?> settings && settings.containsKey(SECURITY_PROFILE)) {
				SecurityProfile selection = readProfileSelection(key, settings.get(SECURITY_PROFILE));
				if (profile != null && profile != selection) {
					throw new IllegalArgumentException("Conflicting securityProfile selections in " + key);
				}
				profile = selection;
			}
		}
		return profile;
	}

	private SecurityProfile readProfileSelection(String key, Object value) {
		AppRookConfig selection;
		try {
			selection = AppRookConfig.of(new JsonObject().put(SECURITY_PROFILE, value));
		} catch (JsonDecodeException | JsonEncodeException invalidProfile) {
			throw new IllegalArgumentException("Invalid securityProfile in " + key
					+ ". Supply Production, Development or Legacy directly or through a complete, resolvable $ENV(...) reference");
		}
		try {
			return selection.getSecurityProfile();
		} catch (IllegalArgumentException conflict) {
			throw new IllegalArgumentException(conflict.getMessage() + " (runtime section " + key + ")");
		}
	}

	private void reportStartupFailure(Throwable failure) {
		List<FileLogOutputProvider> outputs;
		Runnable stopTracing;
		synchronized (this) {
			if (startupCompleted || startupCancelled) return;
			startupCompleted = true;
			stopTracing = startupTracing;
			startupTracing = null;
			outputs = List.copyOf(configuredJsonLogOutputs);
			configuredJsonLogOutputs.clear();
		}
		try {
			if (stopTracing != null) stopTracing.run();
		} finally {
			Runnable closeFiles = () -> FileLogOutputProvider.closeJsonOutputs(outputs,
					ignored -> {
						if (!startupCancelled) getApplication().onBuildException(failure);
					});
			var runtime = getApplication().getApplication();
			if (runtime == null) closeFiles.run();
			else runtime.drainLogOutputs(ignored -> closeFiles.run());
		}
	}

	private boolean reportDeployed(WiApplication deployed) {
		if (startupCancelled) return false;
		AbstractApplication recipient;
		try {
			recipient = getApplication();
		} catch (RuntimeException | Error failure) {
			reportStartupFailure(failure);
			return false;
		}
		if (!beginDeploymentNotification()) return false;
		try {
			recipient.deployed(deployed);
			return true;
		} catch (RuntimeException | Error failure) {
			deployed.logger().error(failure);
			return false;
		}
	}

	// Serialize admission to the notification with stop without holding the monitor in user code.
	private synchronized boolean beginDeploymentNotification() {
		if (startupCompleted || startupCancelled) return false;
		startupCompleted = true;
		startupTracing = null;
		configuredJsonLogOutputs.clear();
		return true;
	}

	private synchronized void cancelStartup() {
		startupCancelled = true;
		startupTracing = null;
		configuredJsonLogOutputs.clear();
	}

	private void initLogProviders(WiApplication application, Logger logger) {
		addLoggerProviders(c -> this.createApplicationDependentLogProvider(application, c), logger,
				getConfig().getJsonObject("logger"));
	}

	private void addLoggerProviders(Function<JsonObject, LogOutputProvider> creator, Logger logger,
			JsonObject loggerConfig) {
		if (loggerConfig == null) {
			return;
		}

		createAndAddLogProviders(creator, loggerConfig, logger::addLogOutputProvider);

		if (loggerConfig.containsKey("audit") && loggerConfig.getJsonObject("audit").getBoolean("enabled", true)) {
			createAndAddLogProviders(creator, loggerConfig.getJsonObject("audit"),
					logger.auditLogger()::addLogOutputProvider);
		}
	}

	private void createAndAddLogProviders(Function<JsonObject, LogOutputProvider> creator, JsonObject loggerConfig,
			Function<LogOutputProvider, ?> addLogOutputProvider) {
		Optional.ofNullable(loggerConfig.getJsonArray("providers")).ifPresent(providers -> {
			for (int i = 0; i < providers.size(); i++) {
				Optional.ofNullable(creator.apply(providers.getJsonObject(i))).ifPresent(addLogOutputProvider::apply);
			}
		});
	}

	private LogOutputProvider createApplicationDependentLogProvider(WiApplication application, JsonObject config) {
		switch (config.getString("type")) {
		case "EVENT-BUS":
			return new EventBusLogOutputProvider(application, EventBusLogOutputConfig.of(config));
		case "WEB":
			return new WebLogOutputProvider(application, WebLogOutputConfig.of(config), hndlrBld -> {
				if (hndlrBld.failed()) {
					hndlrBld.cause().printStackTrace();
				}
			});
		default:
			return null;
		}
	}

	private LogOutputProvider createApplicationIndependentLogProvider(JsonObject config) {
		switch (config.getString("type")) {
		case "CONSOLE":
			return ConsoleLogOutputProvider.defaultConsoleLogOutputProvider();
		case "FILE": {
			var fileConfig = FileLogOutputConfig.of(config);
			var output = new FileLogOutputProvider(fileConfig);
			if (fileConfig.getFormat() == FileLogOutputConfig.Format.JSON_LINES) configuredJsonLogOutputs.add(output);
			return output;
		}
		default:
			return null;
		}
	}

	/**
	 * Deploys the constructed runtime and starts configured outputs before calling the deployed
	 * hook. A runtime deployment failure goes to the wrapper's error hook.
	 */
	void deploy() {
		var runtime = getApplication().getApplication();
		if (!configuredJsonLogOutputs.isEmpty()) {
			runtime.setConfiguredJsonLogOutputs(configuredJsonLogOutputs);
		}
		runtime.onStopping(this::cancelStartup);
		if (startupCancelled) return;
		try {
			runtime.deploy(handlerdeploy -> {
				if (startupCancelled) return;
				if (handlerdeploy.failed()) {
					reportStartupFailure(handlerdeploy.cause());
					return;
				}
				startConfiguredTracing(runtime, handlerdeploy.result());
			});
		} catch (RuntimeException | Error failure) {
			reportStartupFailure(failure);
		}
	}

	private void startConfiguredTracing(WiApplication runtime, WiApplication deployed) {
		try {
			JsonObject settings = getConfig().getJsonObject("tracingConfig");
			if (settings != null && Boolean.TRUE.equals(settings.getValue("enabled"))) {
				SecurityProfile.forDeployment(runtime);
				Executor callback = deploymentCallbackExecutor(runtime);
				runtime.runOnWorker(ignored -> prepareTracing(runtime, deployed, settings, callback));
				return;
			}
		} catch (RuntimeException failed) {
			runtime.logger().warn("Cannot start OpenTelemetry tracing. " + failed.getMessage());
		}
		finishDeployment(runtime, deployed);
	}

	private void prepareTracing(WiApplication runtime, WiApplication deployed, JsonObject settings, Executor callback) {
		if (startupCancelled) return;
		try {
			var provider = OpenTelemetryTracingProvider.start(runtime, settings);
			synchronized (this) {
				if (startupCancelled || startupCompleted) return;
				startupTracing = provider::close;
			}
		} catch (NoClassDefFoundError unavailable) {
			runtime.logger().warn("Cannot start OpenTelemetry tracing. Add approok-observability and its dependencies to the runtime classpath.");
		} catch (RuntimeException failed) {
			runtime.logger().warn("Cannot start OpenTelemetry tracing. " + failed.getMessage());
		} catch (Error failed) {
			resumeDeployment(callback, () -> reportStartupFailure(failed));
			return;
		}
		resumeDeployment(callback, () -> finishDeployment(runtime, deployed));
	}

	private void resumeDeployment(Executor callback, Runnable continuation) {
		if (startupCancelled) return;
		try {
			callback.execute(TraceContext.wrap(continuation));
		} catch (RejectedExecutionException unavailable) {
			reportStartupFailure(unavailable);
		}
	}

	private static Executor deploymentCallbackExecutor(WiApplication runtime) {
		// Bind completion may arrive on the listening server's own Netty event loop.
		var executor = ThreadExecutorMap.currentExecutor();
		if (executor != null) return executor;
		return action -> runtime.runOnContext(ignored -> action.run());
	}

	private void finishDeployment(WiApplication runtime, WiApplication deployed) {
		if (startupCancelled) return;
		try {
			if (deployed instanceof ManagementApplication management) {
				var catalog = management.getRouteCatalog();
				String root = catalog.rootPath().equals("/") ? "" : catalog.rootPath();
				management.logger().info("AppRook Management console at " + catalog.endpoint() + root + "/ui/");
			}
			initLogProviders(runtime, runtime.logger());
			completeDeployment(deployed, metricsConfig);
		} catch (RuntimeException | Error failure) {
			reportStartupFailure(failure);
		}
	}

	private JsonObject configuredOutput(String name) {
		if (!getConfig().containsKey(name)) return null;
		JsonObject settings = getConfig().getJsonObject(name);
		if (settings == null) throw new IllegalArgumentException(name + " must be an object");
		Object enabled = settings.getValue("enabled");
		if (settings.containsKey("enabled") && !(enabled instanceof Boolean)) {
			throw new IllegalArgumentException(name + ".enabled must be a boolean");
		}
		return Boolean.TRUE.equals(enabled) ? settings : null;
	}

	void completeDeployment(WiApplication deployed, JsonObject metricsSettings) {
		JsonObject healthSettings = healthConfig;
		if (metricsSettings == null && healthSettings == null) {
			reportDeployed(deployed);
			return;
		}
		try {
			deployed.runOnWorker(ignored -> startOutputsAndComplete(deployed, metricsSettings, healthSettings));
		} catch (RejectedExecutionException unavailable) {
			reportDeployed(deployed);
		}
	}

	private void startOutputsAndComplete(WiApplication deployed, JsonObject metricsSettings, JsonObject healthSettings) {
		if (startupCancelled) return;
		HealthLifecycle health = healthSettings == null ? null : startHealth(deployed, healthSettings);
		Runnable closeMetrics = null;
		if (metricsSettings != null && !startupCancelled) {
			try {
				var provider = PrometheusMetricsProvider.start(deployed, metricsSettings);
				closeMetrics = provider::close;
				deployed.logger().info("AppRook Prometheus metrics at " + provider.address() + "/metrics");
			} catch (NoClassDefFoundError unavailable) {
				deployed.logger().warn("Cannot start Prometheus metrics. Add approok-observability to the runtime classpath.");
			} catch (IOException | RuntimeException failed) {
				deployed.logger().warn("Cannot start Prometheus metrics. " + failed.getMessage());
			}
		}
		var metricsCleanup = closeMetrics;
		try {
			if (startupCancelled) closeStartupOutputs(health, metricsCleanup);
			else deployed.runOnContext(ignored -> notifyDeployed(deployed, health, metricsCleanup));
		} catch (RejectedExecutionException unavailable) {
			try {
				closeStartupOutputs(health, metricsCleanup);
			} finally {
				reportStartupFailure(unavailable);
			}
		}
	}

	private void notifyDeployed(WiApplication deployed, HealthLifecycle health, Runnable closeMetrics) {
		boolean ready = false;
		try {
			if (reportDeployed(deployed) && !startupCancelled) {
				if (health != null) health.ready().run();
				ready = true;
			}
		} finally {
			if (!ready && (health != null || closeMetrics != null)) {
				Thread.startVirtualThread(() -> closeStartupOutputs(health, closeMetrics));
			}
		}
	}

	private static void closeStartupOutputs(HealthLifecycle health, Runnable closeMetrics) {
		try {
			if (health != null) health.close().run();
		} finally {
			if (closeMetrics != null) closeMetrics.run();
		}
	}

	private HealthLifecycle startHealth(WiApplication deployed, JsonObject settings) {
		try {
			BooleanSupplier endpointReady = deployed instanceof AbstractWebApplication web && web.getEndPointConfig() != null
					? web::isAcceptingHttpTraffic : () -> true;
			if (deployed instanceof MqttBrokerApplication broker) endpointReady = broker::isAcceptingMqttTraffic;
			var provider = HealthCheckProvider.start(deployed, settings, endpointReady);
			deployed.logger().info("AppRook health probes at " + provider.address() + "/livez and /readyz");
			return new HealthLifecycle(provider::deployed, provider::close);
		} catch (NoClassDefFoundError unavailable) {
			deployed.logger().warn("Cannot start health probes. Add approok-observability to the runtime classpath.");
		} catch (IOException | RuntimeException failure) {
			deployed.logger().warn("Cannot start health probes. " + failure.getMessage());
		}
		return null;
	}

	/**
	 * Associates an application's health check provider with lifecycle state.
	 */
	private record HealthLifecycle(Runnable ready, Runnable close) {}

	private void initEnv(Map<String, Object> map) {
		for (Entry<String, Object> entry : map.entrySet()) {
			initEnv(entry, false);
		}
	}

	@SuppressWarnings("unchecked")
	private void initEnv(Entry<String, Object> entry, boolean runtimeSection) {
		if (entry.getValue() == null) {
			return;
		}
		if (entry.getValue() instanceof Map map) {
			if (runtimeSection) {
				Map<String, Object> settings = map;
				for (Entry<String, Object> field : settings.entrySet()) {
					if (!SECURITY_PROFILE.equals(field.getKey())) initEnv(field, false);
				}
			} else {
				initEnv(map);
			}
		} else if (entry.getValue() instanceof ArrayList list) {
			ArrayList<Object> newList = new ArrayList<>();
			for (Object value : list) {
				String val = value.toString();
				if (val.startsWith("$ENV")) {
					val = val.replace("$ENV", "");
					val = val.substring(val.indexOf("(") + 1, val.indexOf(")"));
					newList.add(System.getenv(val));
				} else {
					newList.add(value);
				}
			}
			entry.setValue(newList);
		} else {
			String val = entry.getValue().toString();
			if (val.startsWith("$ENV")) {
				val = val.replace("$ENV", "");
				val = val.substring(val.indexOf("(") + 1, val.indexOf(")"));
				entry.setValue(System.getenv(val));
			}
		}
	}

	private void initConfig() throws Exception {
		if (getParams().contains("-c")) {
			int fileConfigIndex = getParams().indexOf("--f");
			if (fileConfigIndex != -1) {
				try {
					String fileName = getParams().get(fileConfigIndex + 1);
					if (!Files.exists(Paths.get(fileName))) {
						throw new FileNotFoundException(fileName);
					}
					String configs = FileUtil.readFileAsString(Paths.get(fileName).toFile());
					if (configs.substring(0, 1).equals("{")) {
						var parsed = new JsonObject(configs);
						if (parsed.getValue("type") instanceof String type && "GatewayApp".equalsIgnoreCase(type)) {
							checkGatewayTrustFields(configs);
						}
						setConfig(parsed);
					} else if (configs.substring(0, 1).equals("[")) {
						setConfig(new JsonObject(configs));
					} else {
						throw new JsonDecodeException();
					}

				} catch (Exception e) {
					throw e;
				}

			} else {
				throw new Exception("Invalid params for -c");
			}
		}

	}

	// JsonObject keeps the last occurrence. Check the original Gateway file before
	// expanding environment variables so a second store or parent cannot hide the first.
	private static void checkGatewayTrustFields(String json) throws IOException {
		String proxy = "/gatewayConfig/proxyClientConfig";
		String store = proxy + "/trustStoreConfig";
		var seen = new HashSet<String>();
		boolean duplicate = false;
		try (var parser = new JsonFactory().createParser(json)) {
			while (parser.nextToken() != null) {
				if (parser.currentToken() != JsonToken.FIELD_NAME) continue;
				String path = parser.getParsingContext().pathAsPointer().toString();
				if (path.equals("/gatewayConfig") || path.equals(proxy) || path.equals(store)
						|| path.startsWith(store + "/")) {
					if (!seen.add(path)) duplicate = true;
				}
			}
		}
		if (duplicate && seen.contains(store)) {
			throw new JsonDecodeException("Ambiguous gatewayConfig.proxyClientConfig.trustStoreConfig");
		}
	}

	@SuppressWarnings("unchecked")
	private void initInFieldConfigs(Map<String, Object> map) throws IOException {

		for (Entry<String, Object> entry : map.entrySet()) {
			if (entry.getValue() == null) {
				continue;
			}
			if (entry.getValue() instanceof Map m) {
				initInFieldConfigs(m);
			} else if (entry.getValue() instanceof ArrayList a) {
				ArrayList<Object> newList = new ArrayList<Object>();
				for (int i = 0; i < a.size(); i++) {
					String val = a.get(i).toString();
					if (val.startsWith("@FILE")) {
						val = val.replace("@FILE", "");
						val = val.substring(val.indexOf("(") + 1, val.indexOf(")"));

						String configs = FileUtil.readFileAsString(Paths.get(val).toFile());

						if (configs.substring(0, 1).equals("{")) {
							newList.add(new JsonObject(configs));
						} else if (configs.substring(0, 1).equals("[")) {
							newList.add(new JsonArray(configs));
						} else {
							throw new JsonDecodeException();
						}

					} else {
						newList.add(a.get(i));
					}
				}
				entry.setValue(newList);
			} else {
				String val = entry.getValue().toString();
				if (val.startsWith("@FILE")) {
					val = val.replace("@FILE", "");
					val = val.substring(val.indexOf("(") + 1, val.indexOf(")"));
					String configs = FileUtil.readFileAsString(Paths.get(val).toFile());
					if (configs.substring(0, 1).equals("{")) {
						entry.setValue(new JsonObject(configs));
					} else if (configs.substring(0, 1).equals("[")) {
						entry.setValue(new JsonArray(configs));
					} else {
						throw new JsonDecodeException();
					}

				}
			}
		}
	}

	/**
	 * Returns the live startup argument list.
	 *
	 * @return launch arguments, or {@code null} before assignment
	 */
	public List<String> getParams() {
		return params;
	}

	/**
	 * Replaces the argument list used by initialization.
	 *
	 * @param params launch arguments to retain
	 */
	public void setParams(List<String> params) {
		this.params = params;
	}

	/**
	 * Returns the expanded configuration used by the initializer.
	 *
	 * @return current settings, or {@code null} before assignment
	 */
	public JsonObject getConfig() {
		return config;
	}

	/**
	 * Expands supported {@code @FILE(...)} references under {@code application} and {@code $ENV(...)}
	 * references in the configuration, then stores the same object. Expansion mutates the supplied
	 * configuration in place. Missing environment variables resolve to null for ordinary fields.
	 * The runtime security profile is resolved separately, with validation at startup.
	 *
	 * @param config non-null mutable JSON configuration
	 * @throws IOException if reading a referenced file fails
	 */
	public void setConfig(JsonObject config) throws IOException {
		if (config.getJsonObject("application") != null) {
			initInFieldConfigs(config.getJsonObject("application").toMap());
		}
		for (Entry<String, Object> entry : config.toMap().entrySet()) {
			initEnv(entry, RUNTIME_CONFIG_KEYS.contains(entry.getKey()));
		}
		initMqttListenerEnv(config);
		this.config = config;
	}

	/**
	 * Returns the stored initialization callback reference.
	 *
	 * @return the callback, or {@code null} if unset
	 */
	public Handler<AsyncResult<JsonObject>> getInitHandler() {
		return initHandler;
	}

	/**
	 * Stores a callback reference. The configuration-driven launch calls the application lifecycle
	 * hooks directly.
	 *
	 * @param initHandler callback reference to store, or {@code null} to clear it
	 */
	public void setInitHandler(Handler<AsyncResult<JsonObject>> initHandler) {
		this.initHandler = initHandler;
	}

	/**
	 * Returns the wrapper receiving lifecycle hooks.
	 *
	 * @return lifecycle wrapper, or {@code null} before assignment
	 */
	public AbstractApplication getApplication() {
		return application;
	}

	/**
	 * Assigns the wrapper to initialize, build and deploy.
	 *
	 * @param application lifecycle wrapper
	 */
	public void setApplication(AbstractApplication application) {
		this.application = application;
	}

	/**
	 * Returns management settings discovered during construction or set explicitly.
	 *
	 * @return management settings, or {@code null} if absent
	 */
	public ManagementConfig getManagementConfig() {
		return managementConfig;
	}

	/**
	 * Stores management settings for deployment reporting.
	 *
	 * @param managementConfig management settings, or {@code null} if absent
	 */
	public void setManagementConfig(ManagementConfig managementConfig) {
		this.managementConfig = managementConfig;
	}

	@SuppressWarnings("unchecked")
	private void initMqttListenerEnv(JsonObject config) {
		var raw = config.getValue("mqttBrokerConfig");
		if (!(raw instanceof JsonObject) && !(raw instanceof Map<?, ?>)) {
			return;
		}

		var settings = config.getJsonObject("mqttBrokerConfig");
		if (settings.getValue("listeners") instanceof Iterable<?> listeners) {
			for (Object listener : listeners) {
				if (listener instanceof JsonObject object) {
					initEnv(object.toMap());
				} else if (listener instanceof Map<?, ?> map) {
					initEnv((Map<String, Object>) map);
				}
			}
		}
	}
}
