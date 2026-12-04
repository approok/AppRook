package com.approok.app;

import java.io.File;
import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import com.approok.auth.AuthApplication;
import com.approok.core.Arguments;
import com.approok.core.Context;
import com.approok.core.app.AppRookConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.WiApplication;
import com.approok.core.app.WiLabsConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.eventbus.EventBus;
import com.approok.core.eventbus.EventBusConfig;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.lang.LangProvider;
import com.approok.core.log.EventBusLogOutputProvider;
import com.approok.core.log.LogOutputProvider;
import com.approok.core.log.Logger;
import com.approok.log.LoggerApplication;
import com.approok.log.config.LoggerConfig;
import com.approok.management.ManagementApplication;
import com.approok.management.ManagementConfig;
import com.approok.mqtt.broker.MqttBrokerApplication;
import com.approok.mqtt.broker.MqttBrokerConfig;
import com.approok.security.AuthOptions;
import com.approok.security.AuthProvider;
import com.approok.security.Cipher;
import com.approok.security.CipherOptions;
import com.approok.security.user.UserRepository;
import com.approok.web.AbstractController;
import com.approok.web.app.AbstractWebApplication;
import com.approok.web.app.GatewayApplication;
import com.approok.web.app.RestAPIApplication;
import com.approok.web.config.GatewayConfig;
import com.approok.web.config.HttpServerConfig;

/**
 * Constructs a runtime from Java configuration. Supply options matching the application type,
 * build the instance, and register any controllers before deploying it. A builder is mutable
 * and application-specific settings are assigned by reference.
 *
 * {@snippet :
 * import com.approok.app.ApplicationBuilder;
 * import com.approok.core.app.EventBusApplication;
 *
 * ApplicationBuilder.standart().name("orders").build(EventBusApplication.class, built -> {
 *     if (built.failed()) {
 *         throw new IllegalStateException(built.cause());
 *     }
 *     EventBusApplication app = built.result();
 *     app.deploy(deployed -> {
 *         if (deployed.failed()) {
 *             deployed.cause().printStackTrace();
 *         }
 *     });
 * });
 * }
 */
public final class ApplicationBuilder {

	/** Creates an application builder with no entries supplied. */
	public ApplicationBuilder() {
	}

	private WiLabsConfig runtimeConfig;
	private ClusterConfig clusterConfig;
	private boolean cluster;
	private String name;

	private EventBusConfig eventBusConfig;
	private HttpServerConfig endPointConfig;
	private LoggerConfig loggerConfiguration;
	private AuthOptions authOptions;
	private CipherOptions cipherOptions;
	private UserRepository userRepository;
	private ManagementConfig managementConfig;
	private GatewayConfig gatewayConfig;
	private MqttBrokerConfig mqttBrokerConfig;
	private Map<String, Object> attributes;

	private List<AbstractController> controllers;
	private Logger logger;
	private LangProvider langProvider;

	private JsonObject appConfig;

	/**
	 * Creates a builder with no application-specific settings assigned.
	 *
	 * @return fresh mutable builder
	 */
	public static ApplicationBuilder standart() {
		return new ApplicationBuilder();
	}

	/** {@return the management configuration} */
	public ManagementConfig getManagementConfig() {
		return managementConfig;
	}

	/**
	 * Instantiates the requested class through a public {@code (String, AppRookConfig)} or
	 * {@code (String, WiLabsConfig)} constructor and assigns settings understood by the runtime.
	 * When both are available, the builder uses the constructor matching the configuration it holds.
	 * The callback is invoked inline with the constructed instance or the construction exception.
	 * Deploy the instance separately.
	 *
	 * @param <T> runtime type
	 * @param type class declaring the required constructor
	 * @param handler receives construction success or failure
	 */
	public <T extends WiApplication> void build(Class<T> type, Handler<AsyncResult<T>> handler) {

		try {
			T newInstance = construct(type);

			if (logger == null) {
				logger = Logger.create();
				logger.addConsoleOutputProvider();
			}

			newInstance.logger(logger);

			if (newInstance instanceof EventBusApplication ea) {
				ea.setClusterConfig(getClusterConfig());
				ea.setEventBusConfig(getEventBusConfig());
				ea.setAppConfig(appConfig());
			}

			if (newInstance instanceof AbstractWebApplication ra) {
				ra.setEndPointConfig(getEndPointConfig());
			}
			if (newInstance instanceof MqttBrokerApplication broker && mqttBrokerConfig != null) {
				broker.setMqttBrokerConfig(mqttBrokerConfig);
			}

			if (newInstance instanceof AuthApplication aa) {
				aa.setAuthOptions(authOptions);
				aa.setCipherOptions(getCipherOptions());
			}
			
			if (newInstance instanceof GatewayApplication aa) {
				aa.setGatewayConfig(gatewayConfig);

			}

			if (newInstance instanceof LoggerApplication la) {
				la.setLoggerConfig(getLoggerConfig());
			}
			
			if (newInstance instanceof ManagementApplication ma) {
				ma.setManagementConfig(getManagementConfig());
			}

			for (LogOutputProvider provider : logger.logOutputProviders()) {
				if (provider instanceof EventBusLogOutputProvider ep) {
					ep.setContext(newInstance);
				}
			}
			
			newInstance.setLangProvider(langProvider);

			handler.handle(Future.succeededFuture(newInstance));
		} catch (Exception e) {
			e.printStackTrace();
			handler.handle(Future.failedFuture(e));
		}

	}

	private <T extends WiApplication> T construct(Class<T> type) throws ReflectiveOperationException {
		WiLabsConfig config = getWiLabsConfig();
		boolean modern = config instanceof AppRookConfig;
		Constructor<T> constructor;
		try {
			constructor = type.getConstructor(String.class, modern ? AppRookConfig.class : WiLabsConfig.class);
		} catch (NoSuchMethodException missingPreferredConstructor) {
			constructor = type.getConstructor(String.class, modern ? WiLabsConfig.class : AppRookConfig.class);
			if (!modern) {
				config = AppRookConfig.fromLegacy(config);
			}
		}
		return constructor.newInstance(getName(), config);
	}

	/**
	 * Sets the HTTP configuration to apply when building a web application.
	 *
	 * @param endPointConfiguration server settings
	 * @return this builder
	 */
	public ApplicationBuilder withEndpointConfig(HttpServerConfig endPointConfiguration) {
		setEndPointConfig(endPointConfiguration);
		return this;
	}

	/**
	 * Selects the listeners and limits used by an MQTT broker application.
	 *
	 * @param config the configuration to apply
	 * @return this builder
	 */
	public ApplicationBuilder setMqttBrokerConfig(MqttBrokerConfig config) {
		mqttBrokerConfig = java.util.Objects.requireNonNull(config);
		return this;
	}

	/** {@return whether cluster is set} */
	public boolean isCluster() {
		return cluster;
	}

	/**
	 * Stores the cluster flag exposed by {@link #isCluster()}. Supply cluster settings through
	 * {@link #setClusterConfig(ClusterConfig)} for a clustered event bus application.
	 *
	 * @param cluster flag to store
	 * @return this builder
	 */
	public ApplicationBuilder setCluster(boolean cluster) {
		this.cluster = cluster;
		return this;
	}

	/** {@return the name} */
	public String getName() {
		return name;
	}

	/**
	 * Sets the name passed to the runtime constructor.
	 *
	 * @param name runtime application name
	 * @return this builder
	 */
	public ApplicationBuilder name(String name) {
		this.name = name;
		return this;
	}

	/** {@return the authentication and token settings} */
	public AuthOptions getAuthOptions() {
		return authOptions;
	}

	/**
	 * Set AutOptions for AuthAplication
	 *
	 * @param authOptions authentication and token settings
	 * @return this application builder
	 */
	public ApplicationBuilder setAuthOptions(AuthOptions authOptions) {
		this.authOptions = authOptions;
		return this;
	}

	/** {@return the cipher options} */
	public CipherOptions getCipherOptions() {
		return cipherOptions;
	}

	/**
	 * Sets the cipher options to install on a constructed authentication application.
	 *
	 * @param cipherOptions cipher settings for authentication
	 * @return this builder
	 */
	public ApplicationBuilder setCipherOptions(CipherOptions cipherOptions) {
		this.cipherOptions = cipherOptions;
		return this;
	}

	/**
	 * Get {@link getEndPointConfig}
	 *
	 * @return the endpoint configuration
	 */
	public HttpServerConfig getEndPointConfig() {
		return endPointConfig;
	}

	/**
	 * Set {@link setEndPointConfig} for {@link RestAPIApplication} based apps
	 *
	 * @param endPointConfig new endpoint configuration
	 * @return this application builder
	 */
	public ApplicationBuilder setEndPointConfig(HttpServerConfig endPointConfig) {
		this.endPointConfig = endPointConfig;
		return this;
	}

	/**
	 * Get {@link UserRepository} for {@link AuthProvider}
	 *
	 * @return the user repository
	 */
	public UserRepository getUserRepository() {
		return userRepository;
	}

	/**
	 * Set {@link UserRepository} for {@link AuthProvider}
	 *
	 * @param userRepository new user repository
	 * @return this application builder
	 */
	public ApplicationBuilder setUserRepository(UserRepository userRepository) {
		this.userRepository = userRepository;
		return this;
	}

	/**
	 * Get the cluster configuration
	 * 
	 * @return {@link ClusterConfig}
	 */
	public ClusterConfig getClusterConfig() {
		return clusterConfig;
	}

	/**
	 * Set the cluster configuration
	 *
	 * @param clusterConfig new cluster configuration
	 * @return {@link ClusterConfig}
	 */
	public ApplicationBuilder setClusterConfig(ClusterConfig clusterConfig) {
		this.clusterConfig = clusterConfig;
		return this;
	}

	/**
	 * Adds a controller to the builder's list. Register it on the built runtime with
	 * {@link RestAPIApplication#addRestController(AbstractController)} before deployment.
	 *
	 * @param controller controller to store
	 * @return this builder
	 */
	public ApplicationBuilder addRestController(AbstractController controller) {

		if (controllers == null) {
			setControllers(new ArrayList<>());
		}

		controllers.add(controller);
		return this;
	}

	/**
	 * Returns the builder's live controller list.
	 *
	 * @return list, or {@code null} if none has been configured
	 */
	public List<AbstractController> getControllers() {
		return controllers;
	}

	/**
	 * Replaces the stored list by reference. Supply a mutable list if calling
	 * {@link #addRestController(AbstractController)} afterwards.
	 *
	 * @param mControllers replacement list, or {@code null} to clear it
	 * @return this builder
	 */
	public ApplicationBuilder setControllers(List<AbstractController> mControllers) {
		this.controllers = mControllers;
		return this;
	}

	/**
	 * Get Configuration for {@link LoggerApplication}
	 *
	 * @return the logger configuration
	 */
	public LoggerConfig getLoggerConfig() {
		return loggerConfiguration;
	}

	/**
	 * Set Configuration for {@link LoggerApplication}
	 *
	 * @param loggerConfiguration new logger configuration
	 * @return this application builder
	 */
	public ApplicationBuilder withLoggerConfiguration(LoggerConfig loggerConfiguration) {
		this.loggerConfiguration = loggerConfiguration;
		return this;
	}

	/**
	 * Get logger
	 *
	 * @return the logger
	 */
	public Logger getLogger() {
		return logger;
	}

	/**
	 * Set logger to create {@link LoggerApplication} client
	 *
	 * @param logger new logger
	 * @return this application builder
	 */
	public ApplicationBuilder setLogger(Logger logger) {
		this.logger = logger;
		return this;
	}

	/**
	 * Get the {@link EventBus} configuration
	 *
	 * @return the event bus configuration
	 */
	public EventBusConfig getEventBusConfig() {
		return eventBusConfig == null ? EventBusConfig.defaultConfig() : eventBusConfig;
	}

	/**
	 * Set the {@link EventBus} configuration
	 *
	 * @param eventBusConfig new event bus configuration
	 * @return this application builder
	 */
	public ApplicationBuilder setEventBusConfig(EventBusConfig eventBusConfig) {
		this.eventBusConfig = eventBusConfig;
		return this;
	}

	/**
	 * Set the ManagementConfiguration
	 *
	 * @param managementConfig new management configuration
	 * @return this application builder
	 */
	public ApplicationBuilder withManagementConfig(ManagementConfig managementConfig) {
		this.managementConfig = managementConfig;
		return this;
	}

	/**
	 * Returns the attributes stored on this builder.
	 *
	 * @return live map, or {@code null} if no attributes are set
	 */
	public Map<String, Object> atributes() {
		return attributes;
	}

	/**
	 * Stores the attribute map by reference for callers of {@link #atributes()}.
	 *
	 * @param attributes attribute map, or {@code null} to clear it
	 */
	public void setAttributes(Map<String, Object> attributes) {
		this.attributes = attributes;
	}

	/**
	 * Returns application-specific configuration passed to event bus applications.
	 *
	 * @return live settings, or {@code null} if unset
	 */
	public JsonObject appConfig() {
		return appConfig;
	}

	/**
	 * Stores the supplied configuration and expands supported secure object fields immediately.
	 * Pass a mutable JSON object if expansion is needed.
	 *
	 * @param appConfig settings to share with the runtime, or {@code null} to clear them
	 * @return this builder
	 */
	public ApplicationBuilder setAppConfig(JsonObject appConfig) {
		this.appConfig = appConfig;
		initSecureConfig();
		return this;
	}

	/**
	 * Examines top-level fields marked {@code secureObject}. Successful decoding writes a companion
	 * field with a {@code -dec} suffix in the same configuration object. Base64 is decoded directly.
	 * RSA or AES initialization and decryption exceptions are printed. Malformed fields can fail
	 * synchronously before construction.
	 */
	public void initSecureConfig() {
		if (this.appConfig != null) {

			Cipher cipher = null;
			JsonArray encodedFields = null;
			for (String key : appConfig.toMap().keySet()) {
				if (appConfig.getValue(key) instanceof Map) {
					if (appConfig.getJsonObject(key).containsKey("type")
							&& appConfig.getJsonObject(key).getString("type").equals("secureObject")) {

						if (encodedFields == null) {
							encodedFields = new JsonArray();
						}
						String encrytMethod = appConfig.getJsonObject(key).getString("encrytMethod");

						Arguments.checkIfNull(appConfig.getJsonObject(key).getString("val"),
								"secureObject value (val) can not be null!");

						switch (encrytMethod) {
						case "AES":
						case "RSA":
							Arguments.checkIfNull(appConfig.getJsonObject(key).getString("privateKeyPath"),
									"Private key path can not be null!");
							try {

								String privatePathStr = appConfig.getJsonObject(key).getString("privateKeyPath");
								File privateFile = new File(privatePathStr);

								cipher = new Cipher(null, privateFile,
										appConfig.getJsonObject(key).getString("encrytMethod"));
								cipher.init(appConfig.getJsonObject(key).getString("encrytMethod"), null);

								byte[] dataBase64 = Base64.getDecoder()
										.decode(appConfig.getJsonObject(key).getString("val").getBytes());

								byte[] decData = cipher.decrypt(dataBase64);

								encodedFields.add(new JsonObject().put(key, new String(decData)));

							} catch (Exception e) {
								e.printStackTrace();
							}
							break;
						case "BASE64":
							encodedFields.add(new JsonObject().put(key, new String(Base64.getDecoder()
									.decode(appConfig.getJsonObject(key).getString("val").getBytes()))));
							break;
						default:
							Arguments.check(
									!encrytMethod.equals("RSA") && !encrytMethod.equals("AES")
											&& !encrytMethod.equals("BASE64"),
									"Encrypt Method should be RSA, AES or BASE64.");
						}

					}

				}
			}

			if (encodedFields != null) {
				for (Object encodedFieldObj : encodedFields) {
					JsonObject encodedField = (JsonObject) encodedFieldObj;
					for (String key : encodedField.toMap().keySet()) {
						appConfig.put(key + "-dec", encodedField.getString(key));
					}
				}
			}
		}
	}

	/**
	 * Returns runtime settings, creating the default configuration if none was assigned.
	 * Legacy settings are exposed through a live view.
	 *
	 * @return mutable runtime settings
	 */
	public AppRookConfig getAppRookConfig() {
		return AppRookConfig.fromLegacy(getWiLabsConfig());
	}

	/**
	 * Assigns the runtime settings passed to the application constructor.
	 *
	 * @param config runtime settings, or {@code null} to use defaults
	 * @return this builder
	 */
	public ApplicationBuilder setAppRookConfig(AppRookConfig config) {
		this.runtimeConfig = AppRookConfig.toLegacy(config);
		return this;
	}

	/**
	 * Returns the runtime settings passed to the application constructor.
	 *
	 * @return mutable runtime settings
	 * @deprecated use {@link #getAppRookConfig()}
	 */
	@Deprecated
	public WiLabsConfig getWiLabsConfig() {
		if (runtimeConfig == null) {
			runtimeConfig = AppRookConfig.defaultConfig();
		}
		return runtimeConfig;
	}

	/**
	 * Assigns the runtime settings passed to the application constructor.
	 *
	 * @param wiAppConfig runtime settings, or {@code null} to use defaults
	 * @return this builder
	 * @deprecated use {@link #setAppRookConfig(AppRookConfig)}
	 */
	@Deprecated
	public ApplicationBuilder setWiAppConfig(WiLabsConfig wiAppConfig) {
		this.runtimeConfig = wiAppConfig;
		return this;
	}

	/**
	 * Returns the configured provider of localized text.
	 *
	 * @return provider, or {@code null} if unset
	 */
	public LangProvider getLangProvider() {
		return langProvider;
	}

	/**
	 * Sets the provider of localized text to install on the constructed runtime.
	 *
	 * @param langProvider provider, or {@code null} if none is supplied
	 * @return this builder
	 */
	public ApplicationBuilder withLangProvider(LangProvider langProvider) {
		this.langProvider = langProvider;
		return this;
	}

	/** {@return the gateway configuration} */
	public GatewayConfig getGatewayConfig() {
		return gatewayConfig;
	}

	/**
	 * Sets gateway options to install when the builder constructs a gateway application.
	 *
	 * @param gatewayConfig gateway routing and transport settings
	 * @return this builder
	 */
	public ApplicationBuilder setGatewayConfig(GatewayConfig gatewayConfig) {
		this.gatewayConfig = gatewayConfig;
		return this;
	}

}
