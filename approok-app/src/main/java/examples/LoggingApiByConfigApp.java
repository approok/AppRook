package examples;

import com.approok.app.AbstractApplication;
import com.approok.cache.QueueCache;
import com.approok.core.app.WiApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonObject;
import com.approok.core.log.EventBusLogOutputConfig;
import com.approok.core.log.EventBusLogOutputProvider;
import com.approok.core.log.Log;
import com.approok.core.log.Logger;
import com.approok.log.LoggerApplication;
import com.approok.log.LoggerApplicationSpi;
import com.approok.log.store.LogStoreProvider;
import com.approok.provider.core.DataSourceProvider;

/** Publishes a sample event bus log with the settings from a logging profile. */
public class LoggingApiByConfigApp extends AbstractApplication {

	/** Creates the logging API example. */
	public LoggingApiByConfigApp() {
	}

	/**
	 * Starts the application using the supplied logging profile.
	 *
	 * @param args initializer arguments, such as {@code -c --f configs/LoggingApiExample.json}
	 */
	public static void main(String[] args) {
		init(LoggingApiByConfigApp.class, args);
	}

	@Override
	public void built(WiApplication application) {
		if (!(application instanceof LoggerApplication loggerApplication)) {
			throw new IllegalArgumentException("This example requires a LoggingApp profile.");
		}
		loggerApplication.setLoggerApplicationSpi(new LoggerApplicationSpi() {
			@Override
			public void logCaught(Log log, Handler<Boolean> accept) {
				System.out.println("Received log event at level " + log.getLogLevel() + ".");
				accept.handle(true);
			}

			@Override
			public void dataProviderInitializingException(Throwable cause) {
				System.err.println("The configured log store did not initialize.");
			}

			@Override
			public void dataProviderInitialized(DataSourceProvider provider) {
				System.out.println("The configured log store is ready.");
			}

			@Override
			public void beforePushLogs(QueueCache<JsonObject> logs, Handler<Boolean> push) {
				push.handle(true);
			}

			@Override
			public void initLogStoreProvider(Handler<AsyncResult<LogStoreProvider>> ready) {
				ready.handle(Future.succeededFuture(null));
			}
		});
		super.built(application);
	}

	@Override
	public void deployed(WiApplication application) {
		var loggerApplication = (LoggerApplication) application;
		var config = new EventBusLogOutputConfig(loggerApplication.getLoggerConfig().getAnnounceAddress());
		var output = new EventBusLogOutputProvider(application, config);
		Logger.create().addLogOutputProvider(output).info("Example log message");
	}

	@Override
	public void stop(Handler<AsyncResult<Void>> handler) {
		handler.handle(Future.succeededFuture());
	}

	@Override
	public void onBuildException(Throwable exception) {
		System.err.println("The logging example could not start. Check the LoggingApp profile.");
	}
}
