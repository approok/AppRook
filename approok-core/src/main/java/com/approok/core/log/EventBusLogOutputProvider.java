package com.approok.core.log;

import com.approok.core.Context;
import com.approok.core.async.Future;
import com.approok.core.async.Promise;
import com.approok.core.eventbus.Consumer;
import com.approok.core.json.JsonObject;

/**
 * This class is WiLabs Event Bus implementation of {@link LogOutputProvider}
 * for the Wilabs Event bus {@link Consumer}
 * 
 * @author muharrem ugurelli
 *
 */
public class EventBusLogOutputProvider implements LogOutputProvider {

	private Context context;

	private EventBusLogOutputConfig config;

	/**
	 * Creates an event bus log output provider with the supplied context and configuration.
	 *
	 * @param context context for this operation
	 * @param config settings to use
	 */
	public EventBusLogOutputProvider(Context context, EventBusLogOutputConfig config) {
		this.setContext(context);
		this.config(config);

	}

	/**
	 * Returns the resulting event bus log output provider.
	 *
	 * @param context context for this operation
	 * @return the resulting event bus log output provider
	 */
	public static EventBusLogOutputProvider defaultEventBusLogOutputProvider(Context context) {
		EventBusLogOutputProvider provider = new EventBusLogOutputProvider(context, new EventBusLogOutputConfig());
		return provider;

	}

	@Override
	public Future<Void> writeLog(Log log) {

		Promise<Void> promise = Promise.promise();
		if (canBeWritten(log)) {

			JsonObject logObj = log.toJson();

			logObj.put("sourceHost", context.cluster() == null ? null : context.getComAddress());
			logObj.put("sourceName", context.name());
			logObj.put("logLevel", log.getLogLevel());

			getContext().eventBus()
					.publish(getConfig().getLogAnnounceAddress() + "-" + log.getLogLevel().name().toLowerCase(), logObj);
			printConsole(log);
			promise.complete();
		} else {
			promise.complete();
		}
		return promise.future();

	}

	@Override
	public LogOutputConfig config() {
		return config;
	}

	@Override
	public LogOutputProvider config(LogOutputConfig config) {
		this.config = (EventBusLogOutputConfig) config;
		return this;
	}

	/** {@return the configuration} */
	public EventBusLogOutputConfig getConfig() {
		return config;
	}

	/** {@return the context} */
	public Context getContext() {
		return context;
	}

	/**
	 * Sets the context.
	 *
	 * @param context new context
	 */
	public void setContext(Context context) {
		this.context = context;
	}
}
