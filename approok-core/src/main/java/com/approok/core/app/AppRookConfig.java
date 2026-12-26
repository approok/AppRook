package com.approok.core.app;

import com.approok.cache.query.aggregate.AggregateLimits;
import com.approok.cache.snapshot.SnapshotPolicy;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.telemetry.TelemetryConfig;
import com.approok.core.telemetry.WiTelemetryConfig;

import java.io.Serial;

/**
 * Runtime settings for AppRook applications. Use {@link #defaultConfig()} to initialize
 * the execution pool sizes, or {@link #of(JsonObject)} to load runtime settings from JSON.
 */
public class AppRookConfig extends WiLabsConfig {

	@Serial
	private static final long serialVersionUID = 1L;

	/** Creates runtime settings with the thread counts left unset. */
	public AppRookConfig() {
	}

	/** {@return a new configuration with the standard thread counts} */
	public static AppRookConfig defaultConfig() {
		AppRookConfig config = new AppRookConfig();
		config.setContextThreadCount(DEFAULT_THREAD_COUNT);
		config.setWorkerThreadCount(DEFAULT_WORKER_THREAD_COUNT);
		return config;
	}

	/**
	 * Loads runtime settings from a JSON object.
	 *
	 * @param config the JSON runtime settings
	 * @return the decoded configuration
	 */
	public static AppRookConfig of(JsonObject config) {
		return Json.decodeValue(config.encode(), AppRookConfig.class);
	}

	/**
	 * Exposes settings supplied through the legacy API. An existing AppRook configuration is
	 * returned by identity. Other configurations get a stable live view that delegates reads
	 * and writes to the original instance, including any overridden methods.
	 *
	 * @param config a runtime configuration, or {@code null}
	 * @return the modern configuration, a live view of the legacy configuration, or {@code null}
	 */
	public static AppRookConfig fromLegacy(WiLabsConfig config) {
		if (config instanceof AppRookConfig current) return current;
		return config == null ? null : config.appRookConfigView();
	}

	/**
	 * Recovers the original legacy configuration behind a live view so legacy extension
	 * points continue to receive the same object.
	 *
	 * @param config a runtime configuration, or {@code null}
	 * @return the original configuration, or {@code null}
	 */
	public static WiLabsConfig toLegacy(AppRookConfig config) {
		return config instanceof LegacyView view ? view.delegate : config;
	}

	static final class LegacyView extends AppRookConfig {
		@Serial
		private static final long serialVersionUID = 1L;

		private final WiLabsConfig delegate;

		LegacyView(WiLabsConfig delegate) {
			this.delegate = delegate;
		}

		@Override
		public com.approok.core.socket.tcp.TcpMemoryBudget.Settings getTcpMemory() {
			return delegate.getTcpMemory();
		}

		@Override
		public void setTcpMemory(com.approok.core.socket.tcp.TcpMemoryBudget.Settings settings) {
			delegate.setTcpMemory(settings);
		}

		@Override
		public SecurityProfile getSecurityProfile() {
			return delegate.getSecurityProfile();
		}

		@Override
		public void setSecurityProfile(SecurityProfile profile) {
			delegate.setSecurityProfile(profile);
		}

		@Override
		SecurityProfile configuredSecurityProfile() {
			return delegate.configuredSecurityProfile();
		}

		@Override
		public SnapshotPolicy getCacheSnapshotPolicy() {
			return delegate.getCacheSnapshotPolicy();
		}

		@Override
		public void setCacheSnapshotPolicy(SnapshotPolicy value) {
			delegate.setCacheSnapshotPolicy(value);
		}

		@Override
		public AggregateLimits getCacheAggregateLimits() {
			return delegate.getCacheAggregateLimits();
		}

		@Override
		public void setCacheAggregateLimits(AggregateLimits value) {
			delegate.setCacheAggregateLimits(value);
		}

		@Override
		public int getCacheAggregateMaxConcurrent() {
			return delegate.getCacheAggregateMaxConcurrent();
		}

		@Override
		public void setCacheAggregateMaxConcurrent(int value) {
			delegate.setCacheAggregateMaxConcurrent(value);
		}

		@Override
		public String getCachePersistenceDirectory() {
			return delegate.getCachePersistenceDirectory();
		}

		@Override
		public void setCachePersistenceDirectory(String directory) {
			delegate.setCachePersistenceDirectory(directory);
		}

		@Override
		public long getCacheJournalMaxBytes() {
			return delegate.getCacheJournalMaxBytes();
		}

		@Override
		public void setCacheJournalMaxBytes(long bytes) {
			delegate.setCacheJournalMaxBytes(bytes);
		}

		@Override
		public WiTelemetryConfig getWiTelemetryConfig() {
			return delegate.getWiTelemetryConfig();
		}

		@Override
		public void setWiTelemetryConfig(WiTelemetryConfig config) {
			delegate.setWiTelemetryConfig(config);
		}

		@Override
		public TelemetryConfig getTelemetryConfig() {
			return delegate.getTelemetryConfig();
		}

		@Override
		public void setTelemetryConfig(TelemetryConfig config) {
			delegate.setTelemetryConfig(config);
		}

		@Override
		public WiTelemetryConfig resolveTelemetryProducer() {
			return delegate.resolveTelemetryProducer();
		}

		@Override
		public int getContextThreadCount() {
			return delegate.getContextThreadCount();
		}

		@Override
		public void setContextThreadCount(int contextThreadCount) {
			delegate.setContextThreadCount(contextThreadCount);
		}

		@Override
		public int getWorkerThreadCount() {
			return delegate.getWorkerThreadCount();
		}

		@Override
		public void setWorkerThreadCount(int workerThreadCount) {
			delegate.setWorkerThreadCount(workerThreadCount);
		}

		@Serial
		private Object readResolve() {
			return delegate.registerAppRookConfigView(this);
		}
	}
}
