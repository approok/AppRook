package examples;

import com.approok.app.AbstractApplication;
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

		init(GatewayByConfigApp.class, args);
	}

	@Override
	public void deployed(WiApplication wiApplication) {

		/*
		 * CommandLineInput commandLineInput = new CommandLineInput(wiApplication);
		 * commandLineInput.readLine();
		 */

		System.out.println("Gateway example started.");
		wiApplication.eventBus().consumer("GatewayByConfigApp", h -> {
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

	}

	@Override
	public void onBuildException(Throwable exception) {

	}

}
