package examples;

import com.approok.app.AbstractApplication;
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
		init(RestApiBasicAuthByConfigApp.class, args);
	}

	@Override
	public void deployed(WiApplication wiApplication) {
		
		((RestAPIApplication) wiApplication).addRestController(new TestController());
		wiApplication.logger().info("test");
		((RestAPIApplication) wiApplication).webServer().onExceptionCaught(h->{
			System.out.println(h.getClass());
		});
	}

	@Override
	public void stop(Handler<AsyncResult<Void>> handler) {

	}

	@Override
	public void onBuildException(Throwable exception) {

	}

}
