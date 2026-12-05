package examples;

import com.approok.app.AbstractApplication;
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
		init(EventBusByConfigApp.class, args);
	}

	@Override
	public void deployed(WiApplication arApplication) {
		System.out.println("Event bus example started.");
	}

	@Override
	public void stop(Handler<AsyncResult<Void>> handler) {

	}

	@Override
	public void onBuildException(Throwable exception) {

	}

}
