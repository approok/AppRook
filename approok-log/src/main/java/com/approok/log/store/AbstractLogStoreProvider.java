package com.approok.log.store;

import com.approok.core.Context;
import com.approok.log.config.LoggerConfig;

/**
 * Base for log stores that schedule work on an AppRook context and share the logger configuration.
 */
public abstract class AbstractLogStoreProvider implements LogStoreProvider {

	private final LoggerConfig loggerConfig;
	private final Context context;

	/**
	 * Retains the supplied context and settings for use by the backing store.
	 *
	 * @param context application context that schedules store work
	 * @param loggerConfig settings including the backend connection options
	 */
	public AbstractLogStoreProvider(Context context, LoggerConfig loggerConfig) {
		this.loggerConfig = loggerConfig;
		this.context = context;
	}

	public LoggerConfig getLoggerConfig() {
		return loggerConfig;
	}

	/**
	 * Returns the application context used by the store.
	 *
	 * @return configured context
	 */
	public Context getContext() {
		return context;
	}

}
