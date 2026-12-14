package com.approok.management;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.RejectedExecutionException;

import com.approok.core.app.WiApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.app.WiLabsConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.async.Promise;
import com.approok.core.type.AuthType;
import com.approok.core.type.NodeType;
import com.approok.security.BasicAuthProvider;
import com.approok.web.app.RestAPIApplication;

/**
 * REST application hosting management routes, telemetry collection and local administrator authentication.
 */
public class ManagementApplication extends RestAPIApplication {

	private static final long serialVersionUID = 1L;

	private transient ManagementConfig managementConfig = new ManagementConfig();
	private transient volatile ManagementService managementService;
	private transient volatile TrafficTrendService trendService;
	private transient volatile GatewayUniqueIpService uniqueIpService;
	private transient volatile TelemetryHealthService telemetryHealth;
	private transient volatile ResourceHistoryService resourceHistory;
	private transient volatile WorkloadHistoryService workloadHistory;
	private transient volatile PerformanceHistoryService performanceHistory;
	private transient volatile InfrastructureHistoryService infrastructureHistory;
	private transient long endpointPreparation;

	/**
	 * Creates a management application with runtime configuration.
	 * @param name application name
	 * @param config AppRook runtime settings
	 */
	public ManagementApplication(String name, AppRookConfig config) {
		this(name, AppRookConfig.toLegacy(config));
	}

	/**
	 * Creates the application with legacy runtime settings.
	 *
	 * @param name application name
	 * @param wiLabsConfig runtime settings
	 * @deprecated use {@link #ManagementApplication(String, AppRookConfig)}
	 */
	@Deprecated
	public ManagementApplication(String name, WiLabsConfig wiLabsConfig) {
		super(name, wiLabsConfig);
	}

	@Override
	public NodeType nodeType() {
		return NodeType.ManagementApp;
	}

	@Override
	protected void prepareRoutes(Handler<AsyncResult<RouteConfiguration>> handler) {
		long preparation;
		synchronized (this) {
			preparation = ++endpointPreparation;
		}
		try {
			runOnWorker(ignored -> {
				var prepared = prepareManagementRoutes();
				try {
					runOnContext(onContext -> finishRoutePreparation(preparation, prepared, handler));
				} catch (RejectedExecutionException failure) {
					handler.handle(Future.failedFuture(failure));
				}
			});
		} catch (RejectedExecutionException failure) {
			handler.handle(Future.failedFuture(failure));
		}
	}

	private void finishRoutePreparation(long preparation, AsyncResult<RouteConfiguration> prepared,
			Handler<AsyncResult<RouteConfiguration>> handler) {
		synchronized (this) {
			if (preparation == endpointPreparation) {
				handler.handle(prepared);
				return;
			}
		}
		handler.handle(Future.failedFuture("Management HTTP endpoint stopped or replaced during preparation"));
	}

	private AsyncResult<RouteConfiguration> prepareManagementRoutes() {
		try {
			Path userFile = Path.of(getManagementConfig().getUserFile()).toAbsolutePath().normalize();
			var users = new ManagementUserRepository(this, userFile, true);
			var setup = ManagementSetup.prepare(this, userFile, users);
			var ui = ManagementUi.prepare(setup != null);
			return Future.succeededFuture(() -> configureManagementRoutes(users, setup, ui));
		} catch (IOException | RuntimeException failure) {
			return Future.failedFuture(failure);
		}
	}

	private void configureManagementRoutes(ManagementUserRepository users, ManagementSetup setup, ManagementUi.Prepared ui)
			throws IOException {
		if (getEndPointConfig() == null || !getEndPointConfig().isSsl()) {
			throw new IllegalStateException("The management HTTP listener requires TLS (endPointConfig.ssl=true)");
		}
		BasicAuthProvider provider = new BasicAuthProvider();
		provider.setContext(this);
		provider.setUserRepository(users);
		setBasicAuthProvider(provider);
		getEndPointConfig().getHttpSecurityConfig().setAuthType(AuthType.BASIC);

		configureRoutes();
		ManagementUi.register(getRouter(), setup, ui);
	}

	@Override
	protected void configureRoutes() throws IOException {
		super.configureRoutes();
		addRestController(new ControllerTelemetry(TelemetryRetention.resolve(getAppRookConfig(), getManagementConfig())));
		addRestController(new ControllerTelemetryHealth(telemetryHealth));
		addRestController(new ControllerClusterTelemetry());
		addRestController(new ControllerNodes());
		addRestController(new ControllerResourceHistory(resourceHistory));
		addRestController(new ControllerWorkloadHistory(workloadHistory));
		addRestController(new ControllerCaches());
		addRestController(new ControllerQueues());
		addRestController(new ControllerConsumers());
		addRestController(new ControllerTCPServers());
		addRestController(new ControllerHttpServers());
		addRestController(new ControllerTraffic());
		var telemetry = getAppRookConfig().getTelemetryConfig();
		var health = telemetry == null ? null : telemetry.health();
		int refreshIntervalMs = health == null ? com.approok.core.telemetry.TelemetryConfig.Health.DEFAULT.pollIntervalMs()
				: health.pollIntervalMs();
		addRestController(new ControllerMqtt(refreshIntervalMs));
		addRestController(new ControllerStream(refreshIntervalMs));
		addRestController(new ControllerTrafficHistory(trendService, uniqueIpService));
		addRestController(new ControllerPerformanceHistory(performanceHistory));
		addRestController(new ControllerInfrastructureHistory(infrastructureHistory));
		if (trendService != null) addRestController(new ControllerTrafficTrends(trendService));
		if (uniqueIpService != null) addRestController(new ControllerGatewayUniqueIp(uniqueIpService));
	}

	@Override
	public <T extends WiApplication> WiApplication initEndPoint(Handler<AsyncResult<T>> handler) {
		if (getEndPointConfig() == null || !getEndPointConfig().isSsl()) {
			handler.handle(Future.failedFuture("The management HTTP listener requires TLS (endPointConfig.ssl=true)"));
			return this;
		}
		return super.initEndPoint(handler);
	}

	@Override
	public <T extends WiApplication> void deploy(Handler<AsyncResult<T>> handler) {
		Promise<T> deployment = Promise.promise();
		deployment.future().onComplete(handler);
		var runtimeConfig = getAppRookConfig();
		try {
			runtimeConfig.getSecurityProfile();
		} catch (IllegalArgumentException failure) {
			deployment.tryFail(failure);
			return;
		}
		var telemetryConfig = runtimeConfig.getTelemetryConfig();
		try {
			if (telemetryConfig != null && telemetryConfig.trends() != null && telemetryConfig.trends().enabled()) {
				trendService = new TrafficTrendService(this, telemetryConfig.trends());
			}
			if (telemetryConfig != null && telemetryConfig.gatewayUniqueIp() != null && telemetryConfig.gatewayUniqueIp().enabled()) {
				uniqueIpService = new GatewayUniqueIpService(this, telemetryConfig.gatewayUniqueIp());
			}
			if (telemetryConfig != null && telemetryConfig.resourceHistory() != null && telemetryConfig.resourceHistory().enabled()) {
				resourceHistory = new ResourceHistoryService(this, telemetryConfig.resourceHistory());
				workloadHistory = new WorkloadHistoryService(this, telemetryConfig.resourceHistory());
			}
			if (telemetryConfig != null && telemetryConfig.performance() != null && telemetryConfig.performance().enabled()) {
				performanceHistory = new PerformanceHistoryService(this, telemetryConfig.performance());
			}
			if (telemetryConfig != null && telemetryConfig.infrastructureHistory() != null && telemetryConfig.infrastructureHistory().enabled()) {
				infrastructureHistory = new InfrastructureHistoryService(this, telemetryConfig.infrastructureHistory());
			}
			telemetryHealth = new TelemetryHealthService(this, TelemetryRetention.resolve(getAppRookConfig(), getManagementConfig()), trendService,
					uniqueIpService, resourceHistory, performanceHistory, infrastructureHistory,
					() -> managementService == null ? null : managementService.getTelemetryCollector());
		} catch (IOException | RuntimeException failure) {
			closeHistory();
			deployment.tryFail("Could not initialize Management telemetry history");
			return;
		}
		super.<T>deploy(deployed -> {
			if (deployed.failed()) {
				closeHistory();
				deployment.tryFail(deployed.cause());
				return;
			}
			ManagementService service;
			try {
				service = new ManagementService(this, getManagementConfig());
				managementService = service;
				if (trendService != null) trendService.start();
				if (uniqueIpService != null) uniqueIpService.start();
				if (resourceHistory != null) resourceHistory.start();
				if (workloadHistory != null) workloadHistory.start();
				if (performanceHistory != null) performanceHistory.start();
				if (infrastructureHistory != null) infrastructureHistory.start();
				telemetryHealth.start();
			} catch (RuntimeException failure) {
				rollbackDeployment(failure, deployment);
				return;
			}
			service.init(telemetry -> {
				if (telemetry.failed()) {
					logger().warn("Management telemetry collector did not initialize");
				}
				deployment.tryComplete(deployed.result());
			});
		});
	}

	private <T extends WiApplication> void rollbackDeployment(RuntimeException failure, Promise<T> deployment) {
		// A failed start must release the port even if the route-drain scheduler is unavailable.
		var listener = webServer().beforeStop(Future::succeededFuture);
		Handler<AsyncResult<Void>> closed = stopped -> {
			if (stopped.failed() && stopped.cause() != failure) failure.addSuppressed(stopped.cause());
			// NIO can defer releasing the listening socket until its selector deregisters it.
			listener.getWorkerGroup().shutdownGracefully().addListener(terminated -> {
				if (!terminated.isSuccess() && terminated.cause() != failure) failure.addSuppressed(terminated.cause());
				deployment.tryFail(failure);
			});
		};
		try {
			stopApplication(closed);
		} catch (RuntimeException cleanupFailure) {
			if (cleanupFailure != failure) failure.addSuppressed(cleanupFailure);
			listener.stopGracefully().onComplete(closed);
		}
	}

	@Override
	public void stopApplication(Handler<AsyncResult<Void>> handler) {
		synchronized (this) {
			endpointPreparation++;
		}
		closeHistory();
		var service = managementService;
		if (service != null) {
			service.stop();
		}
		super.stopApplication(handler);
	}

	private void closeHistory() {
		if (telemetryHealth != null) telemetryHealth.close();
		if (resourceHistory != null) resourceHistory.close();
		if (workloadHistory != null) workloadHistory.close();
		if (performanceHistory != null) performanceHistory.close();
		if (infrastructureHistory != null) infrastructureHistory.close();
		if (uniqueIpService != null) uniqueIpService.close();
		if (trendService != null) trendService.close();
	}

	/**
	 * Stores management endpoint and service settings for startup.
	 * @param cfg management configuration
	 */
	public void setManagementConfig(ManagementConfig cfg) {
		this.managementConfig = cfg == null ? new ManagementConfig() : cfg;
	}

	/** {@return the management configuration} */
	public ManagementConfig getManagementConfig() {
		return managementConfig;
	}
}
