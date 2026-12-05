package examples;

import java.util.Locale;

import com.approok.app.AbstractApplication;
import com.approok.core.app.WiApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;

/**
 * Launches an application with configuration-driven language settings and demonstrates access to localized text after deployment.
 */
public class LangProviderByConfigApp extends AbstractApplication {

	/** Creates a lang provider by configuration app with its default settings. */
	public LangProviderByConfigApp() {
	}

	/**
	 * Starts the application using the supplied launch arguments.
	 *
	 * @param args initializer arguments, typically {@code -c --f path/to/config.json}
	 */
	public static void main(String[] args) {
		init(LangProviderByConfigApp.class, args);
	}

	@Override
	public void deployed(WiApplication arApplication) {
		System.out.println(arApplication.lang().val("category-list.chair.gamer"));
		arApplication.setLocale(Locale.forLanguageTag("tr-TR"));
		System.out.println(arApplication.lang().val("category-list.chair.gamer"));
	}
	
	 @Override
	public void built(WiApplication microservice) {
		super.built(microservice);
	}

	@Override
	public void stop(Handler<AsyncResult<Void>> handler) {

	}

	@Override
	public void onBuildException(Throwable exception) {

	}

}
