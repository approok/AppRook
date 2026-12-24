package examples;

import com.approok.app.AbstractApplication;
import com.approok.app.ApplicationInitializer;
import com.approok.core.app.WiApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.web.app.RestAPIApplication;

/** Launches a configured REST runtime and registers its example controller after construction. */
public class RestApiBasicAuthByConfigApp extends AbstractApplication {

	/** Creates a rest API basic auth by configuration app with its default settings. */
	public RestApiBasicAuthByConfigApp() {
	}

	/**
	 * Starts the application using the supplied launch arguments.
	 *
	 * @param args initializer arguments, typically {@code -c --f path/to/config.json}
	 */
	public static void main(String[] args) {
		launch(args);
	}

	static RestApiBasicAuthByConfigApp launch(String[] args) {
		// Only the standalone launcher owns the process exit status.
		var app = new RestApiBasicAuthByConfigApp() {
			private final ApplicationInitializer initializer = new ApplicationInitializer(args, this);

			@Override
			public ApplicationInitializer getApplicationInitializer() {
				return initializer;
			}

			@Override
			public void onBuildException(Throwable failure) {
				System.err.println("REST startup failed: " + failure.getClass().getSimpleName());
				System.exit(1);
			}
		};
		app.getApplicationInitializer().init();
		// File loading can fail before the initializer invokes a lifecycle callback.
		if (app.getConfig() == null) throw new IllegalStateException("REST configuration was not loaded");
		return app;
	}

	@Override
	public void deployed(WiApplication arApplication) {
		
		((RestAPIApplication) arApplication).addRestController(new TestController());
		arApplication.logger().info("test");
		((RestAPIApplication) arApplication).webServer().onExceptionCaught(h->{
			System.out.println(h.getClass());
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
