package examples;

import com.approok.app.AbstractApplication;
import com.approok.app.ApplicationInitializer;
import com.approok.core.app.WiApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;

/** Launches an event bus runtime using the application type and cluster settings read from JSON. */
public class EventBusByConfigApp extends AbstractApplication {

	/** Creates an event bus by configuration app with its default settings. */
	public EventBusByConfigApp() {
	}

	/**
	 * Starts the application using the supplied launch arguments.
	 *
	 * @param args initializer arguments, typically {@code -c --f path/to/config.json}
	 */
	public static void main(String[] args) {
		launch(args);
	}

	static EventBusByConfigApp launch(String[] args) {
		// Only the standalone launcher owns the process exit status.
		var app = new EventBusByConfigApp() {
			private final ApplicationInitializer initializer = new ApplicationInitializer(args, this);

			@Override
			public ApplicationInitializer getApplicationInitializer() {
				return initializer;
			}

			@Override
			public void onBuildException(Throwable failure) {
				System.err.println("Event bus startup failed: " + failure.getClass().getSimpleName());
				System.exit(1);
			}
		};
		app.getApplicationInitializer().init();
		// File loading can fail before the initializer invokes a lifecycle callback.
		if (app.getConfig() == null) throw new IllegalStateException("Event bus configuration was not loaded");
		return app;
	}

	@Override
	public void deployed(WiApplication arApplication) {
		System.out.println("Event bus example started.");
	}

	@Override
	public void stop(Handler<AsyncResult<Void>> handler) {
		var runtime = getApplication();
		runtime.stopApplication(result -> {
			if (result.succeeded()) {
				runtime.getContextEventLoopGroup().shutdownGracefully();
				runtime.getWorkerEventLoopGroup().shutdownGracefully();
			}
			handler.handle(result);
		});
	}

	@Override
	public void onBuildException(Throwable exception) {

	}

}
