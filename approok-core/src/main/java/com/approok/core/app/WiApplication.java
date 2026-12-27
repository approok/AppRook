package com.approok.core.app;

import com.approok.cache.Caching;
import com.approok.core.Context;
import com.approok.core.SslConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Futures;
import com.approok.core.async.Handler;
import com.approok.core.cluster.Cluster;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.ClusterMessaging;
import com.approok.core.eventbus.EventBus;
import com.approok.core.eventbus.EventBusConfig;
import com.approok.core.json.JsonObject;
import com.approok.core.log.DrainableLogOutputProvider;
import com.approok.core.log.FileLogOutputProvider;
import com.approok.core.telemetry.AppRookClusterTelemetryProducer;
import com.approok.core.telemetry.AppRookTelemetry;
import com.approok.core.telemetry.AppRookTelemetryType;
import com.approok.core.telemetry.RuntimeTracer;
import com.approok.core.telemetry.WiTelemetryConfig;
import com.approok.core.tls.JksConfig;
import com.approok.core.tls.KeyStoreConfig;
import com.approok.core.tls.PfxConfig;
import com.approok.core.tls.SSLEngineConfig;
import com.approok.core.type.DiscoveryType;
import com.approok.core.utils.ANSI;
import com.approok.core.utils.AppRookUUID;
import com.approok.core.utils.StartupBanner;
import io.netty.handler.ssl.ClientAuth;
import io.netty.handler.ssl.OpenSsl;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Runtime application with configuration, bootstrap and lifecycle callbacks. Deployment
 * starts the configured services and reports the result through its callback.
 * Application subclasses supply node metadata for use during discovery.
 * @author Muharrem Ugurelli
 * @see AppRookApplication
 */
public abstract class WiApplication extends Context {

	private static final long serialVersionUID = 7880479461718102016L;
	private transient volatile List<FileLogOutputProvider> configuredJsonLogOutputs = List.of();
	/** Application spi. */
	private ApplicationSpi applicationSpi;
	/** App configuration. */
	private JsonObject appConfig;
	/** Clustered. */
	private boolean clustered;
	/** Cluster configuration. */
	private ClusterConfig clusterConfig;
	/** Event bus configuration. */
	private EventBusConfig eventBusConfig;
	/** Runtime configuration. */
	private WiLabsConfig wiLabsConfig;
	private volatile SecurityProfile deploymentSecurityProfile;
	private transient volatile long clusterTelemetryTimerId = -1;
	private transient CompletableFuture<AsyncResult<Void>> tracingShutdown;
	private transient CompletableFuture<Void> stoppingSignal;

	/**
	 * Creates an application with the supplied name and runtime configuration.
	 * @param name application name
	 * @param appRookConfig the runtime configuration
	 */
	public WiApplication(String name, AppRookConfig appRookConfig) {
		this(name, AppRookConfig.toLegacy(appRookConfig));
	}

	/**
	 * Creates an application with the supplied name and runtime configuration.
	 *
	 * @param name name
	 * @param wiLabsConfig runtime configuration for this operation
	 * @deprecated Use {@link #WiApplication(String, AppRookConfig)} for new configurations.
	 */
	@Deprecated
	public WiApplication(String name, WiLabsConfig wiLabsConfig) {
		super(validateStartupConfig(wiLabsConfig));
		try {
			setId(AppRookUUID.timeBasedUUID().toString());
			setName(name);
		} catch (Exception e) {
			logger().error("WiApplication - Create -> Exception Message : " + e.getMessage() + " Stack Trace : " + e.getStackTrace());
		}
	}

	private static WiLabsConfig validateStartupConfig(WiLabsConfig config) {
		config.getSecurityProfile();
		return config;
	}

	/**
	 * Returns the validated profile for this deployment, independent of live settings edits.
	 *
	 * @throws IllegalStateException if deployment has not selected a profile
	 */
	final SecurityProfile deploymentSecurityProfile() {
		SecurityProfile selected = deploymentSecurityProfile;
		if (selected == null) {
			throw new IllegalStateException("The application has not selected a security profile for deployment");
		}
		return selected;
	}

	/**
	 * Starts the application using its configuration.
	 * @param <T> application type expected by the caller
	 * @param handler receives the deployed application or a startup failure
	 */
	public <T extends WiApplication> void deploy(Handler<AsyncResult<T>> handler) {
		AppRookConfig runtime;
		SecurityProfile startupProfile;
		try {
			runtime = getAppRookConfig();
			startupProfile = runtime.getSecurityProfile();
		} catch (RuntimeException failure) {
			handler.handle(Future.failedFuture(failure));
			return;
		}
		synchronized (this) {
			if (tracingShutdown != null && tracingShutdown.isDone()) tracingShutdown = null;
			if (stoppingSignal != null && stoppingSignal.isDone()) stoppingSignal = null;
		}
		java.util.concurrent.atomic.AtomicBoolean completed = new java.util.concurrent.atomic.AtomicBoolean();
		Handler<AsyncResult<T>> complete = result -> {
			if (!completed.compareAndSet(false, true)) return;
			if (result.failed() && caching != null) {
                Future<Void> closing;
                try { closing = caching.closeReplicationAsync(); }
                catch (RuntimeException cleanup) {
                    result.cause().addSuppressed(cleanup);
                    handler.handle(result);
                    return;
                }
                Handler<AsyncResult<Void>> afterClose = cleanup -> {
                    if (cleanup.failed()) result.cause().addSuppressed(cleanup.cause());
                    handler.handle(result);
                };
                if (closing.isComplated()) afterClose.handle(closing);
                else closing.onComplete(afterClose);
                return;
			}
			handler.handle(result);
		};
		try {
			if (eventBus != null) eventBus.close();
			deploymentSecurityProfile = startupProfile;
			WiTelemetryConfig telemetry = runtime.resolveTelemetryProducer();
			boolean configuredProducer = runtime.getWiTelemetryConfig() != null
					|| (runtime.getTelemetryConfig() != null && runtime.getTelemetryConfig().producer() != null);

			if (isClustered()) {
				this.cluster = Cluster.create(this, getClusterConfig());
				this.setClusterName(cluster.getName());
				this.caching = new Caching(cluster);
				this.eventBus = new EventBus(cluster, getEventBusConfig());
				this.messageging = new ClusterMessaging(cluster);
			} else {
				this.caching = new Caching(this);
				this.eventBus = new EventBus(this, getEventBusConfig());
			}
			startApplication(isClustered(), isClustered() || configuredProducer ? telemetry : null, closeHistoryOnFailedDeploy(complete));
			
		} catch (Exception e) {
			complete.handle(Future.failedFuture(e));
		}
	}

	/**
	 * Releases the current deployment's event bus resources before reporting a failed startup step.
	 * Capture the bus before starting asynchronous work so a late failure cannot close a newer bus.
	 *
	 * @param <T> deployment result type
	 * @param handler the original deployment completion callback
	 * @return a callback that closes this deployment's bus on failure before forwarding the result
	 */
	protected final <T> Handler<AsyncResult<T>> closeHistoryOnFailedDeploy(Handler<AsyncResult<T>> handler) {
		var owner = eventBus;
		return result -> {
			if (result.failed() && owner != null) {
				try { owner.close(); }
				catch (RuntimeException failure) { result.cause().addSuppressed(failure); }
			}
			handler.handle(result);
		};
	}

	@SuppressWarnings("unchecked")
	private <T> void startApplication(boolean clustered, WiTelemetryConfig telemetry, Handler<AsyncResult<T>> handler) {
		try {

			printStartupBanner();

			if (clustered) {
				SslConfig sslConfiguration = clusterConfig.getSslConfiguration();
				if (sslConfiguration.isSsl()) {
					if (initializeSslConfig(sslConfiguration, handler)) {
						return;
					}
				}

				Map<String, Object> nodeAttributes = new HashMap<String, Object>();
				nodeAttributes.put("clusterName", getClusterConfig().getClusterName());
				nodeAttributes.put("name", getName());
				nodeAttributes.put("nodeType", nodeType().value);
				
				nodeAttributes.put("isHttpDiscoveryServer", 
							getClusterConfig().getDiscoverySpiConfig().getDiscoveryType()==DiscoveryType.HTTP &&
							getClusterConfig().getDiscoverySpiConfig().getHttpDiscoveryServerConfig()!= null);
				
				setAttributes(nodeAttributes);
				initAttributes(getAttributes());
				caching().initializePersistence();

				joinCluster(handlerJoin -> {

					if (handlerJoin.succeeded()) {
						initEventBus(true, hndlrInitEventBus -> {
							if (hndlrInitEventBus.succeeded()) {
								initSystemConsumers();

								try {
									var pool = AppRookTelemetry.init(this, telemetry);
									Object isDiscoveryServerAttr = getAttributes() != null ? getAttributes().get("isHttpDiscoveryServer") : null;
									boolean isDiscoveryServer = isDiscoveryServerAttr instanceof Boolean b ? b.booleanValue() : false;
									if (isDiscoveryServer && telemetry.allows(AppRookTelemetryType.CLUSTER)) {
										clusterTelemetryTimerId = AppRookClusterTelemetryProducer.start(this, pool, 1000, 2000);
									}
								} catch (RuntimeException failure) {
									handler.handle(Future.failedFuture(failure));
									return;
								}

								System.gc();
								handler.handle(Future.succeededFuture((T) this));
							} else {
								handler.handle(Future.failedFuture(hndlrInitEventBus.cause()));
							}
						});

					} else {
						handler.handle(Future.failedFuture(handlerJoin.cause()));
					}

				});

			} else {
				initEventBus(false, hndlrInitEventBus -> {
					if (hndlrInitEventBus.succeeded()) {
						initSystemConsumers();
						if (telemetry != null) {
							try {
								if (getAttributes() == null) setAttributes(new HashMap<>());
								AppRookTelemetry.init(this, telemetry);
							} catch (RuntimeException failure) {
								handler.handle(Future.failedFuture(failure));
								return;
							}
						}
						handler.handle(Future.succeededFuture((T) this));
					} else {
						handler.handle(Future.failedFuture(hndlrInitEventBus.cause()));
					}

				});

			}
		} catch (Exception e) {
			handler.handle(Future.failedFuture(e));
		}

	}

	private void printStartupBanner() {

		String clusterName = getClusterConfig() == null ? null : getClusterConfig().getClusterName();
		StartupBanner.print(StartupBanner.Info.of(clusterName, name(),id(), Context.APPROOK_VERSION));

	}

	private <T> boolean initializeSslConfig(SslConfig sslConfiguration, Handler<AsyncResult<T>> handler) {
		// initialize Ssl configuration

		KeyStoreConfig keyStoreOptions = null;
		KeyStoreConfig trustKeyStoreOptions = null;

		if (sslConfiguration.getKeyStoreType().equalsIgnoreCase("JKS")) {
			keyStoreOptions = new JksConfig().setKeySotoreFile(sslConfiguration.getKeyStoreFilePath()).setPassword(sslConfiguration.getKeyStorePassword());
		}

		if (sslConfiguration.getKeyStoreType().startsWith("PKCS12")) {
			keyStoreOptions = new PfxConfig().setKeySotoreFile(sslConfiguration.getKeyStoreFilePath()).setPassword(sslConfiguration.getKeyStorePassword());
		}

		if (sslConfiguration.getTrustStoreType().equalsIgnoreCase("JKS")) {
			trustKeyStoreOptions = new JksConfig().setKeySotoreFile(sslConfiguration.getTrustStoreFilePath()).setPassword(sslConfiguration.getTrustStorePassword());
		}

		if (sslConfiguration.getTrustStoreType().equalsIgnoreCase("PKCS12")) {
			trustKeyStoreOptions = new PfxConfig().setKeySotoreFile(sslConfiguration.getTrustStoreFilePath()).setPassword(sslConfiguration.getTrustStorePassword());
		}

		if (keyStoreOptions == null) {

			handler.handle(Future.failedFuture("Invalid KeyStore Type -> " + sslConfiguration.getKeyStoreType()));
			return true;

		}

		clusterConfig.getDiscoverySpiConfig().setKeyStoreConfig(keyStoreOptions);
		clusterConfig.getDiscoverySpiConfig().getClientConfig().setSsl(true);

		clusterConfig.getDiscoverySpiConfig().getServerConfig().setSsl(true);
		clusterConfig.getDiscoverySpiConfig().getServerConfig().setClientAuth(ClientAuth.REQUIRE);

		clusterConfig.getDiscoverySpiConfig().getClientConfig().setTrustStoreConfig(trustKeyStoreOptions);
		clusterConfig.getDiscoverySpiConfig().getServerConfig().setTrustStoreConfig(trustKeyStoreOptions);

		clusterConfig.getDiscoverySpiConfig().getClientConfig().setKeyStoreConfig(keyStoreOptions);
		clusterConfig.getDiscoverySpiConfig().getServerConfig().setKeyStoreConfig(keyStoreOptions);

		clusterConfig.getCommunicationSpiConfig().setSsl(true);
		clusterConfig.getCommunicationSpiConfig().setClientAuth(ClientAuth.REQUIRE).setSsl(true);
		// A listener or client may already have been materialized before deployment.
		clusterConfig.getCommunicationSpiConfig().getServerConfig().setSsl(true);
		clusterConfig.getCommunicationSpiConfig().getServerConfig().setClientAuth(ClientAuth.REQUIRE);
		clusterConfig.getCommunicationSpiConfig().getClientConfig().setSsl(true);

		clusterConfig.getCommunicationSpiConfig().setKeyStoreConfig(keyStoreOptions);
		clusterConfig.getCommunicationSpiConfig().getClientConfig().setTrustStoreConfig(trustKeyStoreOptions);
		clusterConfig.getCommunicationSpiConfig().getServerConfig().setTrustStoreConfig(trustKeyStoreOptions);

		clusterConfig.getCommunicationSpiConfig().getClientConfig().setKeyStoreConfig(keyStoreOptions);
		clusterConfig.getCommunicationSpiConfig().getServerConfig().setKeyStoreConfig(keyStoreOptions);

		if (sslConfiguration.getSslEngine().equalsIgnoreCase("OpenSSL")) {
			if (OpenSsl.isAvailable()) {

				clusterConfig.getDiscoverySpiConfig().getServerConfig().setSslEngineConfig(SSLEngineConfig.OPENSSL_ENGINE_CONFIG);
				clusterConfig.getDiscoverySpiConfig().getClientConfig().setSslEngineConfig(SSLEngineConfig.OPENSSL_ENGINE_CONFIG);

				clusterConfig.getCommunicationSpiConfig().setSslEngineConfig(SSLEngineConfig.OPENSSL_ENGINE_CONFIG);
				clusterConfig.getCommunicationSpiConfig().setSslEngineConfig(SSLEngineConfig.OPENSSL_ENGINE_CONFIG);
			} else {
				logger().warn("Ssl Engine is set as OpenSSL but The OpenSsl is not available ");
			}

		}
		return false;

	}

	/**
	 * Lets subclasses add attributes to the node descriptor before discovery.
	 *
	 * @param attributes mutable attributes to publish for this node
	 */
	public abstract void initAttributes(Map<String, Object> attributes);

	private void initSystemConsumers() {

		// TODO add health check consumer and firstly start WiLabs System check and
		// trigger SPI check

		eventBus().consumer("stop-app-" + getId(), hndlrStop -> {
			if (getApplicationSpi() != null) {
				getApplicationSpi().stop(hndlrSpiStop -> {

					if (hndlrSpiStop.succeeded()) {
						stopApplication(hndlr -> {
							if (hndlr.failed()) {
								hndlr.cause().printStackTrace();
							}
						});
					} else {
						hndlrSpiStop.cause().printStackTrace();
					}
				});
			}
		});



	}

	/**
	 * Registers a brief callback that observes the start of runtime shutdown.
	 *
	 * @param action the operation to perform
	 */
	public void onStopping(Runnable action) {
		stoppingSignal().thenRun(action);
	}

	private synchronized CompletableFuture<Void> stoppingSignal() {
		if (stoppingSignal == null) stoppingSignal = new CompletableFuture<>();
		return stoppingSignal;
	}

	/**
	 * Requests runtime shutdown and waits for configured outputs and tracing to finish.
	 * A failed log drain is reported after stopping runtime services.
	 * @param handler callback for shutdown success or failure
	 */
	public void stopApplication(Handler<AsyncResult<Void>> handler) {
		stoppingSignal().complete(null);
		var files = configuredJsonLogOutputs;
		drainLogOutputs(drained -> stopRuntime(stopped -> {
			var outcome = stopped.failed() || drained.succeeded() ? stopped : drained;
			if (files == null || files.isEmpty()) handler.handle(outcome);
			else FileLogOutputProvider.closeJsonOutputs(files, failure ->
					handler.handle(failure == null || outcome.failed() ? outcome : Future.failedFuture(failure)));
		}));
	}

	/**
	 * Drains the regular and audit outputs that need the running transport.
	 * Called before runtime teardown and when a partially configured application fails to start.
	 *
	 * @param handler the aggregate outcome of the drains
	 */
	public void drainLogOutputs(Handler<AsyncResult<Void>> handler) {
		var logger = logger();
		var outputs = new LinkedHashSet<>(logger.logOutputProviders());
		if (logger.auditLogger() != null) outputs.addAll(logger.auditLogger().logOutputProviders());
		var pending = new ArrayList<Future<Void>>();
		for (var output : outputs) {
			if (output instanceof DrainableLogOutputProvider drainable) {
				try {
					pending.add(drainable.closeAsync());
				} catch (RuntimeException failure) {
					pending.add(Future.failedFuture(failure));
				}
			}
		}
		if (pending.isEmpty()) {
			// Preserve synchronous shutdown callbacks when this runtime has no transport to drain.
			handler.handle(Future.succeededFuture());
			return;
		}
		Futures.join(pending.toArray(Future<?>[]::new)).onComplete(result ->
				handler.handle(result.succeeded() ? Future.succeededFuture() : Future.failedFuture(result.cause())));
	}

	/**
	 * Assigns ownership of JSON Lines outputs created by the configuration launcher. Runtime
	 * shutdown waits for these outputs for up to five seconds off the event loop.
	 * @param outputs JSON Lines file outputs owned by this runtime
	 */
	public void setConfiguredJsonLogOutputs(List<FileLogOutputProvider> outputs) {
		configuredJsonLogOutputs = List.copyOf(outputs);
	}

	private void stopRuntime(Handler<AsyncResult<Void>> handler) {
		RuntimeTracer tracing = null;
		CompletableFuture<AsyncResult<Void>> completion;
		synchronized (this) {
			if (tracingShutdown == null) {
				tracing = tracer();
				if (tracing != null) {
					tracingShutdown = new CompletableFuture<>();
					tracer(null);
				}
			}
			completion = tracingShutdown;
		}
		if (completion == null) {
			stopApplicationServices(handler);
			return;
		}
		completion.thenAccept(handler::handle);
		if (tracing != null) {
			var closing = tracing;
			stopApplicationServices(stopped -> {
				try {
					closing.stop(() -> completion.complete(stopped));
				} catch (RuntimeException failure) {
					completion.complete(stopped.failed() ? stopped : Future.failedFuture(failure));
				}
			});
		}
	}

	private void stopApplicationServices(Handler<AsyncResult<Void>> handler) {
		var currentCluster = cluster();
		Future<Void> cacheClosed = null;
		try {
			if (eventBus() != null) eventBus().close();
			if (clusterTelemetryTimerId >= 0) cancel(clusterTelemetryTimerId);
			var pool = AppRookTelemetry.get(this);
			if (pool != null) pool.stop();
			logger().info("Application Stopping..");
			if (currentCluster == null) {
				var currentCache = caching();
				cacheClosed = currentCache == null ? Future.succeededFuture() : currentCache.closeReplicationAsync();
			}
		} catch (Exception failure) {
			handler.handle(Future.failedFuture(failure));
			return;
		}

		Handler<AsyncResult<Void>> stopped = result -> {
			if (result.succeeded()) logger().info("Application Stopped");
			handler.handle(result);
		};
		if (cacheClosed != null) {
			if (cacheClosed.isComplated()) stopped.handle(cacheClosed);
			else cacheClosed.onComplete(stopped);
		} else {
			currentCluster.stop(stopped);
		}
	}

	/**
	 * Processes a runtime configuration update and reports the outcome.
	 *
	 * @param config configuration object submitted for the update
	 * @param handler callback that receives the boolean result or a reported failure
	 */
	public void runConfiguration(JsonObject config, Handler<AsyncResult<Boolean>> handler) {
		try {
			/*
			 * boolean clusterConfigChanged = false; boolean eventBusConfigchanged = false;
			 * boolean serviceNameChanged = false; boolean loggerChanged = false;
			 * 
			 * logger().info( "Wi-System : Analyzing - configuration request parts");
			 * 
			 * if (config.containsKey("clusterConfiguration")) {
			 * 
			 * clusterConfigChanged = !config.getJsonObject("clusterConfiguration")
			 * .equals(new JsonObject(Json.encode(getBuilder().getClusterConfiguration())));
			 * if (clusterConfigChanged) { logger().infoLP
			 * "Wi-System : Cluster Configuration change detected" ); } }
			 * 
			 * if (config.containsKey("eventBusConfiguration")) { eventBusConfigchanged =
			 * !config.getJsonObject("eventBusConfiguration") .equals(new
			 * JsonObject(Json.encode(getBuilder().getClusterConfiguration())));
			 * logger().info("Wi-System : Cluster Configuration change detected" ); }
			 * 
			 * if (config.containsKey("serviceName")) { serviceNameChanged =
			 * !config.getString("serviceName").equals(getBuilder().getServiceName());
			 * logger().info( "Wi-System : Service Name change detected" ); }
			 * 
			 * if (config.containsKey("logger")) { loggerChanged =
			 * !config.getJsonObject("logger") .equals(new
			 * JsonObject(Json.encode(getBuilder().getLogger()))); logger().info(
			 * "Wi-System : Logger Options change detected" ); }
			 * 
			 * if (eventBusConfigchanged) {
			 * getBuilder().setEventBusConfiguration(Json.decodeValue(
			 * config.getJsonObject("eventBusConfiguration").toString(),
			 * EventBusConfiguration.class)); initEventBus(); }
			 * 
			 * if (loggerChanged) { this.setLogger(Logger.create(this,
			 * config.getJsonObject("logger").getString("announceAddress"))); }
			 * 
			 * if (clusterConfigChanged || serviceNameChanged) {
			 * 
			 * System.out.println(ANSI.ANSI_YELLOW +
			 * "Wi-System : Critical Configuration changed. service restarting.." +
			 * ANSI.ANSI_RESET); if (clusterConfigChanged) {
			 * getBuilder().setClusterConfiguration(Json.decodeValue(
			 * config.getJsonObject("clusterConfiguration").toString(),
			 * ClusterConfiguration.class)); }
			 * 
			 * stopMicroService(stopHandler -> {
			 * 
			 * if (stopHandler.succeeded()) { System.out.println( ANSI.ANSI_GREEN +
			 * "Wi-System : Service restarted successfully " + ANSI.ANSI_RESET);
			 * deployService(deployHandler -> {
			 * 
			 * handler.handle(Future.succeededFuture(true)); });
			 * 
			 * } else { System.out.println(ANSI.ANSI_GREEN +
			 * "Wi-System : Service restart failed" + ANSI.ANSI_RESET);
			 * handler.handle(Future.failedFuture(stopHandler.cause())); }
			 * 
			 * });
			 * 
			 * } else { handler.handle(Future.succeededFuture(false)); }
			 */
		} catch (Exception e) {
			e.printStackTrace();
			handler.handle(Future.failedFuture(e));
		}

	}

	/**
     * Returns the application-specific settings supplied during initialization.
     *
     * @return the application configuration
     */
	public JsonObject appConfig() {
		return appConfig;
	}

	/** {@return the application spi} */
	public ApplicationSpi getApplicationSpi() {
		return applicationSpi;
	}

	/**
	 * Sets the application spi.
	 *
	 * @param applicationSpi new application spi
	 */
	public void setApplicationSpi(ApplicationSpi applicationSpi) {
		this.applicationSpi = applicationSpi;
	}

	/**
	 * Sets the app configuration.
	 *
	 * @param appConfig new app configuration
	 */
	public void setAppConfig(JsonObject appConfig) {
		this.appConfig = appConfig;
	}

	/** {@return whether clustered is set} */
	public boolean isClustered() {
		return clustered;
	}

	/**
	 * Sets the clustered.
	 *
	 * @param clustered new clustered
	 */
	public void setClustered(boolean clustered) {
		this.clustered = clustered;
	}

	/** {@return the cluster configuration} */
	public ClusterConfig getClusterConfig() {
		return clusterConfig;
	}

	/**
	 * Sets the cluster configuration.
	 *
	 * @param clusterConfig new cluster configuration
	 */
	public void setClusterConfig(ClusterConfig clusterConfig) {
		this.clusterConfig = clusterConfig;
		this.clustered = clusterConfig != null;
	}

	/** {@return the event bus configuration} */
	public EventBusConfig getEventBusConfig() {
		return eventBusConfig == null ? EventBusConfig.defaultConfig() : eventBusConfig;
	}

	/**
	 * Sets the event bus configuration.
	 *
	 * @param eventBusConfig new event bus configuration
	 */
	public void setEventBusConfig(EventBusConfig eventBusConfig) {
		this.eventBusConfig = eventBusConfig;
	}

	/**
	 * {@return the configuration attached to this runtime}
	 * @deprecated Use {@link #getAppRookConfig()}.
	 */
	@Override
	@Deprecated
	public WiLabsConfig getWiLabsConfig() {
		return wiLabsConfig;
	}

	/**
	 * Replaces the configuration attached to this runtime.
	 *
	 * @param wiLabsConfig the runtime configuration
	 * @deprecated Use {@link #setAppRookConfig(AppRookConfig)}.
	 */
	@Override
	@Deprecated
	public void setWiLabsConfig(WiLabsConfig wiLabsConfig) {
		this.wiLabsConfig = wiLabsConfig;
	}

}
