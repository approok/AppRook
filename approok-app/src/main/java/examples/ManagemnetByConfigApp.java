package examples;

import com.approok.app.AbstractApplication;
import com.approok.core.app.WiApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.log.LoggerApplication;
import com.approok.provider.mongodb.MongoDbConnectionOptions;
import com.approok.web.app.RestAPIApplication;

/** Starts an application from configuration and demonstrates management service startup. */
public class ManagemnetByConfigApp extends AbstractApplication {

	/** Creates a managemnet by configuration app with its default settings. */
	public ManagemnetByConfigApp() {
	}

	/**
	 * Starts the application using the supplied launch arguments.
	 *
	 * @param args initializer arguments, typically {@code -c --f path/to/config.json}
	 */
	public static void main(String[] args) {
		init(ManagemnetByConfigApp.class, args);
	}

	@Override
	public void built(WiApplication microservice) {

		super.built(microservice);

	}

	@Override
	public void deployed(WiApplication arApplication) {
	

	}



	@Override
	public void stop(Handler<AsyncResult<Void>> handler) {

	}

	@Override
	public void onBuildException(Throwable exception) {

	}

}
