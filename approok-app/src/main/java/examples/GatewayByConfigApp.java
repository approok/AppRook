package examples;

import com.approok.app.AbstractApplication;
import com.approok.app.ApplicationInitializer;
import com.approok.core.app.WiApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;

/**
 * Launches a gateway runtime using routes and server settings loaded by the application initializer.
 */
public class GatewayByConfigApp extends AbstractApplication {

	/** Creates a gateway by configuration app with its default settings. */
	public GatewayByConfigApp() {
	}

	/**
	 * Starts the application using the supplied launch arguments.
	 *
	 * @param args initializer arguments, typically {@code -c --f path/to/config.json}
	 */
	public static void main(String[] args) {
		launch(args);
	}

	static GatewayByConfigApp launch(String[] args) {
		// Only the standalone launcher owns the process exit status.
		var app = new GatewayByConfigApp() {
			private final ApplicationInitializer initializer = new ApplicationInitializer(args, this);

			@Override
			public ApplicationInitializer getApplicationInitializer() {
				return initializer;
			}

			@Override
			public void onBuildException(Throwable failure) {
				System.err.println("Gateway startup failed: " + failure.getClass().getSimpleName());
				System.exit(1);
			}
		};
		app.getApplicationInitializer().init();
		// File loading can fail before the initializer invokes a lifecycle callback.
		if (app.getConfig() == null) throw new IllegalStateException("Gateway configuration was not loaded");
		return app;
	}

	@Override
	public void deployed(WiApplication arApplication) {

		/*
		 * CommandLineInput commandLineInput = new CommandLineInput(arApplication);
		 * commandLineInput.readLine();
		 */

		System.out.println("Gateway example started.");
		arApplication.eventBus().consumer("GatewayByConfigApp", h -> {
			try {
				System.out.println("Gateway example received a message.");
				h.replySuccess();
			} catch (Exception e) {
				e.printStackTrace();
			}

		});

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
