package com.approok.log;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;

import com.approok.core.app.WiApplication;
import com.approok.core.app.AppRookApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.app.WiLabsConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.log.Log;
import com.approok.core.telemetry.TraceContext;
import com.approok.core.type.NodeType;
import com.approok.log.config.LoggerConfig;
import com.approok.log.store.CouchBaseLogStoreProvider;
import com.approok.log.store.LogStoreProvider;
import com.approok.log.store.MongoDbLogStoreProvider;
import com.approok.provider.core.DataSourceProvider;
import com.approok.provider.core.nosql.NoSQLProvider;
import com.approok.provider.core.sql.SQLProvider;
import com.approok.provider.couchbase.CouchBaseConnectionOptions;
import com.approok.provider.mongodb.MongoDbConnectionOptions;
import com.approok.web.app.RestAPIApplication;

import io.netty.handler.codec.http.HttpMethod;

/**
 * Hosts log ingestion and retrieval over the event bus and, when configured, HTTP. Set
 * {@link #setLoggerConfig(LoggerConfig) the logger configuration} before deployment.
 * Configure a user repository to register the HTTP routes with {@code LOGGER} and {@code VIEWER}
 * roles. The service can receive logs in a local queue and optionally persist batches.
 * @author muharrem ugurelli
 */
public class LoggerApplication extends RestAPIApplication {

	private static final long serialVersionUID = 1L;

	/** Logger configuration. */
	private LoggerConfig loggerConfig;
	/**
	 * The optional OTLP exporter attached to this logger.
	 */
	private volatile OtlpLogExporter otlpLogExporter;

	/** Store provider. */
	private volatile LogStoreProvider storeProvider;

	/** No SQL provider. */
	private NoSQLProvider<?> noSQLProvider;
	/** Logger service spi. */
	private LoggerApplicationSpi loggerServiceSpi;

	/** Log receiver. */
	private volatile LogReceiver logReceiver;
	/** Pending drains for receivers retired by this application. */
	private final Set<CompletableFuture<Void>> receiverDrains = new HashSet<>();
	/** Identifies the deployment whose receiver may still be installed. */
	private volatile long receiverGeneration;
	/** Whether shutdown has begun for the current generation of receivers. */
	private boolean receiversStopping;
	/** Log collector. */
	protected LogCollector mLogCollector;

	/**
	 * Creates the application before deployment. Supply logger-specific settings separately with
	 * {@link #setLoggerConfig(LoggerConfig)}.
	 *
	 * @param name application name
	 * @param config runtime configuration
	 */
	public LoggerApplication(String name, AppRookConfig config) {
		this(name, AppRookConfig.toLegacy(config));
	}

	/**
	 * Creates the application with legacy runtime settings.
	 *
	 * @param name application name
	 * @param wiLabsConfig runtime settings
	 * @deprecated use {@link #LoggerApplication(String, AppRookConfig)}
	 */
	@Deprecated
	public LoggerApplication(String name, WiLabsConfig wiLabsConfig) {
		super(name, wiLabsConfig);
	}

	/**
	 * Deploys the base application and starts logger setup after successful deployment. The
	 * success callback can run before the optional persistent store finishes connecting. Use the
	 * logger SPI to observe built-in store initialization.
	 *
	 * @param <T> expected application type
	 * @param handler receives this deployed application or the base deployment failure
	 */
	@SuppressWarnings("unchecked")
	@Override
	public <T extends WiApplication> void deploy(Handler<AsyncResult<T>> handler) {
		long generation = beginReceiverGeneration();
		super.<AppRookApplication>deploy(superHandler -> {
			if (superHandler.succeeded()) {
				if (!isActiveGeneration(generation)) {
					handler.handle(Future.failedFuture("Logger deployment is no longer active"));
					return;
				}
				if (getLoggerConfig() != null && getLoggerConfig().getOtlp() != null) {
					var exporter = new OtlpLogExporter(getLoggerConfig().getOtlp(), getLoggerAppSpi());
					otlpLogExporter = exporter;
					getContextEventLoopGroup().terminationFuture().addListener(ignored -> exporter.close());
				}
				initLoggerService(superHandler.result(), true, true, generation);
				handler.handle(Future.succeededFuture((T) this));
			} else {
				handler.handle(Future.failedFuture(superHandler.cause()));
			}
		});
	}

	/** Stops the application and closes its built-in database store before acknowledging shutdown. */
	@Override
	public void stopApplication(Handler<AsyncResult<Void>> handler) {
		var shutdown = stopReceivers();
		super.stopApplication(result -> shutdown.drained().thenRun(() -> finishStoreShutdown(shutdown.store(), result, handler)));
	}

	private synchronized long beginReceiverGeneration() {
		if (receiversStopping) {
			logReceiver = null;
			storeProvider = null;
		}
		receiversStopping = false;
		return ++receiverGeneration;
	}

	private synchronized boolean isActiveGeneration(long generation) {
		return !receiversStopping && generation == receiverGeneration;
	}

	private synchronized ReceiverShutdown stopReceivers() {
		if (!receiversStopping) {
			receiversStopping = true;
			retireReceiver(logReceiver);
		}
		return new ReceiverShutdown(CompletableFuture.allOf(receiverDrains.toArray(CompletableFuture[]::new)), storeProvider);
	}

	private record ReceiverShutdown(CompletableFuture<Void> drained, LogStoreProvider store) {}

	private void retireReceiver(LogReceiver receiver) {
		if (receiver == null) return;
		var drain = new CompletableFuture<Void>();
		receiverDrains.add(drain);
		receiver.stopPersistence(() -> {
			drain.complete(null);
			synchronized (this) {
				receiverDrains.remove(drain);
			}
		});
	}

	private void finishStoreShutdown(LogStoreProvider store, AsyncResult<Void> stopped, Handler<AsyncResult<Void>> handler) {
		if (store instanceof CouchBaseLogStoreProvider couchbaseStore) {
			closeStore(couchbaseStore::close, stopped, handler);
		} else if (store instanceof MongoDbLogStoreProvider mongoStore) {
			closeStore(mongoStore::close, stopped, handler);
		} else {
			handler.handle(stopped);
		}
	}

	private void closeStore(Runnable close, AsyncResult<Void> stopped,
			Handler<AsyncResult<Void>> handler) {
		// SDK disconnect can block while the app's worker still has storage work in flight.
		Thread.startVirtualThread(TraceContext.wrap(() -> {
			AsyncResult<Void> result = stopped;
			try {
				close.run();
			} catch (RuntimeException error) {
				if (stopped.succeeded()) {
					result = Future.failedFuture(error);
				} else if (stopped.cause() != error) {
					stopped.cause().addSuppressed(error);
				}
			}
			AsyncResult<Void> completed = result;
			try {
				runOnContext(ignored -> handler.handle(completed));
			} catch (RejectedExecutionException error) {
				handler.handle(completed);
			}
		}));
	}

	String oauthProducerService(String clientId) {
		var exporter = otlpLogExporter;
		return exporter == null || clientId == null ? null : exporter.oauthProducerService(clientId);
	}

	void exportLog(Log log, String producerService) {
		var exporter = otlpLogExporter;
		if (exporter != null) exporter.offer(log, producerService);
	}

	/** {@return records dropped by the active receiver when its local log queue reaches capacity} */
	public long getLocalLogQueueDroppedCount() {
		var receiver = getLogReceiver();
		return receiver == null ? 0 : receiver.localQueueDroppedCount();
	}

	/** {@return counters for the acknowledged database write path} */
	public LogPersistenceStats getLogPersistenceStats() {
		var receiver = getLogReceiver();
		return receiver == null ? new LogPersistenceStats(0, 0, 0, 0, 0) : receiver.persistenceStats();
	}

	/**
	 * Summarizes the acknowledged log writer. Cache evictions and OTLP delivery have separate counters.
	 *
	 * @param stored records acknowledged by the store
	 * @param failedAttempts record write attempts that failed
	 * @param retried record writes retried after failure
	 * @param dropped unconfirmed records discarded by the writer
	 * @param pending outstanding records, including writes in progress
	 */
	public record LogPersistenceStats(long stored, long failedAttempts, long retried, long dropped, int pending) {}

	/** {@return local OTLP transport counters, or null when the exporter is disabled} */
	public OtlpLogExportStats getOtlpLogExportStats() {
		var exporter = otlpLogExporter;
		return exporter == null ? null : exporter.stats();
	}

	/**
	 * Records accepted by the OTLP peer, external copies dropped (including by SPI), and records
	 * still queued.
	 *
	 * @param accepted the number of accepted events
	 * @param dropped the number of dropped items
	 * @param queued the number of items waiting to be processed
	 */
	public record OtlpLogExportStats(long accepted, long dropped, int queued) {}

	private void initLoggerService(AppRookApplication application, boolean initProvider, boolean initController, long generation) {
		if (!isActiveGeneration(generation)) return;

		try {

			logger().info("LoggerService Initializing: " + getName());

			if (getLoggerConfig().getDataProviderConnectionOptions() != null) {
				var spi = getLoggerAppSpi();
				initStoreForGeneration(application, generation, handlerInitProvider -> {
					if (handlerInitProvider.succeeded()) {
						if (!installConfiguredReceiver(application, getStoreProvider(), generation)) return;

						if (spi != null) {
							spi.dataProviderInitialized(handlerInitProvider.result());
						}
						logger().info("LoggerService successfully initialized: " + getName());
					} else if (generation == receiverGeneration) {
						if (spi != null) {
							spi.dataProviderInitializingException(handlerInitProvider.cause());
						} else {
							handlerInitProvider.cause().printStackTrace();
						}
					}
				});
			} else {

				if (getLoggerAppSpi() != null) {

					getLoggerAppSpi().initLogStoreProvider(hndlrInit -> {
						if (!isActiveGeneration(generation)) return;

						if (hndlrInit.succeeded()) {
							installConfiguredReceiver(application, hndlrInit.result(), generation);
						} else {
							hndlrInit.cause().printStackTrace();
						}

					});

				} else {
					installConfiguredReceiver(application, null, generation);

				}

				logger().info("LoggerService successfully initialized: " + getName());

			}

			if (getEndPointConfig() != null && initController) {

				ControllerLogger controllerLogger = new ControllerLogger();
				controllerLogger.setWiApplication(this);
				mLogCollector = new LogCollector(this, getStoreProvider(), getLoggerConfig());
				if (getLoggerConfig().getUserRepository() != null) {
					this.router.route("addLog", getEndPointConfig().getRootPath() + "/addLog", "role:LOGGER", HttpMethod.POST).handler(controllerLogger::addLog);
					this.router.route("allLogs", getEndPointConfig().getRootPath() + "/allLogs", "role:VIEWER", HttpMethod.GET).handler(controllerLogger::fetchLogs);
				} else {
					this.addRestController(controllerLogger);
				}

			}

		} catch (Exception e) {
			logger().error(e);
		}

	}

	/**
	 * Applies the base application configuration followed by any provided {@code loggerConfiguration}.
	 * Supply complete logger properties when replacing them. Store setup may continue after the callback.
	 *
	 * @param config JSON configuration update
	 * @param handler receives whether an update ran, or a configuration failure
	 */
	@Override
	public void runConfiguration(JsonObject config, Handler<AsyncResult<Boolean>> handler) {
		long generation = receiverGeneration;
		super.runConfiguration(config, handlerRunConfig -> {

			if (handlerRunConfig.succeeded()) {
				if (!isActiveGeneration(generation)) {
					handler.handle(Future.succeededFuture(false));
					return;
				}
				try {

					boolean loggerConfigurationChanged = false;
					boolean loggerConfigurationDPChanged = false;
					boolean announceAddressChanged = false;

					if (config.containsKey("loggerConfiguration") || handlerRunConfig.result()) {

						loggerConfigurationChanged = !config.getJsonObject("loggerConfiguration")
								.equals(new JsonObject(Json.encode(getLoggerConfig())));

						announceAddressChanged = !config.getJsonObject("loggerConfiguration")
								.getString("announceAddress").equals(getLoggerConfig().getAnnounceAddress());

						if (config.getJsonObject("loggerConfiguration").containsKey("dataProviderConnectionOptions")) {

							loggerConfigurationDPChanged = !config.getJsonObject("loggerConfiguration")
									.getJsonObject("dataProviderConnectionOptions").equals(new JsonObject(
											Json.encode(getLoggerConfig().getDataProviderConnectionOptions())));

						}

						if (loggerConfigurationChanged) {
							getLoggerConfig().setAnnounceAddress(
									config.getJsonObject("loggerConfiguration").getString("announceAddress"));
							getLoggerConfig().setCachedLogCount(
									config.getJsonObject("loggerConfiguration").getInteger("cachedLogCount"));
							getLoggerConfig().setPushBatchSize(
									config.getJsonObject("loggerConfiguration").getInteger("pushBatchSize"));
						}

						if (loggerConfigurationDPChanged || announceAddressChanged) {
							if (getLoggerConfig()
									.getDataProviderConnectionOptions() instanceof MongoDbConnectionOptions) {

								MongoDbConnectionOptions mongoDbConnectionOptions = Json.decodeValue(
										config.getJsonObject("loggerConfiguration")
												.getJsonObject("dataProviderConnectionOptions").toString(),
										MongoDbConnectionOptions.class);

								getLoggerConfig().setDataProviderConnectionOptions(mongoDbConnectionOptions);

							}
						} else if (getLoggerConfig()
								.getDataProviderConnectionOptions() instanceof CouchBaseConnectionOptions) {

							CouchBaseConnectionOptions couchBaseConnectionOptions = Json.decodeValue(
									config.getJsonObject("loggerConfiguration")
											.getJsonObject("dataProviderConnectionOptions").toString(),
									CouchBaseConnectionOptions.class);

							getLoggerConfig().setDataProviderConnectionOptions(couchBaseConnectionOptions);
						}

						initLoggerService(this, loggerConfigurationDPChanged, handlerRunConfig.result(), generation);

						handler.handle(Future.succeededFuture(true));
					} else {
						handler.handle(Future.succeededFuture(false));
					}

				} catch (Exception e) {
					handler.handle(Future.failedFuture(e));
				}
			} else {
				handler.handle(Future.failedFuture(handlerRunConfig.cause()));
			}

		});

	}

	/**
	 * Starts the built-in MongoDB or Couchbase log store for the configured connection type.
	 * Call only with one of those connection options set. Unsupported or absent settings skip setup
	 * without invoking the handler. Synchronous initialization exceptions are logged.
	 *
	 * @param application application context to use for the connection
	 * @param handler receives the provider or an asynchronous initialization failure
	 */
	public void initDataProvider(WiApplication application, Handler<AsyncResult<DataSourceProvider>> handler) {

		try {
			if (getLoggerConfig().getDataProviderConnectionOptions() != null) {

				if (getLoggerConfig().getDataProviderConnectionOptions() instanceof MongoDbConnectionOptions) {
					MongoDbLogStoreProvider dbLogStoreProvider = new MongoDbLogStoreProvider(application, getLoggerConfig());
					setStoreProvider(dbLogStoreProvider);
					dbLogStoreProvider.initConnection(handler);
				}

				if (getLoggerConfig().getDataProviderConnectionOptions() instanceof CouchBaseConnectionOptions) {
					CouchBaseLogStoreProvider dbLogStoreProvider = new CouchBaseLogStoreProvider(application, getLoggerConfig());
					setStoreProvider(dbLogStoreProvider);
					dbLogStoreProvider.initConnection(handler);
				}

			}
		} catch (Exception e) {
			logger().error(e.getMessage());
		}

	}

	@Override
	public NodeType nodeType() {
		return NodeType.LoggingApp;
	}

	/** {@return the no SQL provider} */
	public NoSQLProvider<?> getNoSQLProvider() {
		return noSQLProvider;
	}

	/**
	 * Sets the no SQL provider.
	 *
	 * @param noSQLProvider new no SQL provider
	 */
	public void setNoSQLProvider(NoSQLProvider<?> noSQLProvider) {
		this.noSQLProvider = noSQLProvider;
	}

	/** {@return the logger service spi} */
	public LoggerApplicationSpi getLoggerAppSpi() {
		return loggerServiceSpi;
	}

	/**
	 * Installs optional customization for log admission, export, batch flushing and store startup.
	 * Set the SPI before deployment to configure the export worker and observe initialization.
	 *
	 * @param loggerServiceSpi callback implementation, or {@code null} to use the defaults
	 */
	public void setLoggerApplicationSpi(LoggerApplicationSpi loggerServiceSpi) {
		this.loggerServiceSpi = loggerServiceSpi;
	}

	/** {@return the logger configuration} */
	public LoggerConfig getLoggerConfig() {
		return loggerConfig;
	}

	/**
	 * Assigns the configuration used at deployment. Replacing this reference does not rebuild an
	 * existing receiver or its event bus registrations.
	 *
	 * @param loggerConfig logger configuration to use
	 */
	public void setLoggerConfig(LoggerConfig loggerConfig) {
		this.loggerConfig = loggerConfig;
	}

	/** {@return the store provider} */
	public LogStoreProvider getStoreProvider() {
		return storeProvider;
	}

	/**
	 * Sets the store provider.
	 *
	 * @param storeProvider new store provider
	 */
	public void setStoreProvider(LogStoreProvider storeProvider) {
		this.storeProvider = storeProvider;
	}

	/** {@return the log receiver} */
	public LogReceiver getLogReceiver() {
		return logReceiver;
	}

	/**
	 * Sets the log receiver.
	 *
	 * @param logReceiver new log receiver
	 */
	public synchronized void setLogReceiver(LogReceiver logReceiver) {
		if (this.logReceiver == logReceiver) return;
		if (receiversStopping) {
			retireReceiver(logReceiver);
			return;
		}
		var previous = this.logReceiver;
		this.logReceiver = logReceiver;
		retireReceiver(previous);
	}

	private synchronized void initStoreForGeneration(AppRookApplication application, long generation,
			Handler<AsyncResult<DataSourceProvider>> handler) {
		if (isActiveGeneration(generation)) initDataProvider(application, handler);
	}

	private synchronized boolean installConfiguredReceiver(AppRookApplication application, LogStoreProvider provider, long generation) {
		if (!isActiveGeneration(generation)) return false;
		setLogReceiver(new LogReceiver(application, provider, getLoggerConfig().getAnnounceAddress(),
				getLoggerConfig().getCachedLogCount(), getLoggerConfig().getPushBatchSize()));
		return true;
	}

}
