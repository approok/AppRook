package examples;

import com.approok.app.AbstractApplication;
import com.approok.core.app.WiApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;

/** Runs the application initializer for a local logging configuration. */
public class LocalLogByConfigApp extends AbstractApplication {

	/** Creates a local log by configuration app with its default settings. */
	public LocalLogByConfigApp() {
	}

	/**
	 * Starts the application using the supplied launch arguments.
	 *
	 * @param args initializer arguments, typically {@code -c --f path/to/config.json}
	 */
	public static void main(String[] args) {
		init(LocalLogByConfigApp.class, args);
	}

	int l =0;
	@Override
	public void deployed(WiApplication wiApplication) {
	try {
			wiApplication.periodic(h -> {
				wiApplication.logger().error("tesst log -> "+ l);
				l++;
			}, 100, 1000);

		} catch (Exception e) {
			e.printStackTrace();
		}

	}

	@Override
	public void stop(Handler<AsyncResult<Void>> handler) {

	}

	@Override
	public void onBuildException(Throwable exception) {

	}

}
