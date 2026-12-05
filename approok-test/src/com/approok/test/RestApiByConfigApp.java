package com.approok.test;

import java.util.Hashtable;

import javax.naming.Context;
import javax.naming.directory.DirContext;
import javax.naming.directory.InitialDirContext;

import com.approok.app.AbstractApplication;
import com.approok.core.app.WiApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.web.app.RestAPIApplication;

import io.netty.util.concurrent.ScheduledFuture;

/**
 * Manual REST startup example. It attempts a directory bind before starting the configured
 * runtime and registers a test controller when deployment succeeds.
 */
public class RestApiByConfigApp extends AbstractApplication {

	/** Creates a rest API by configuration app with its default settings. */
	public RestApiByConfigApp() {
	}
	static int i = 0;

	/**
	 * Runs the example's directory connection attempt and then starts the application initializer.
	 *
	 * @param args configuration launch arguments, such as {@code -c --f path/to/config.json}
	 */
	public static void main(String[] args) {
		String directoryUrl = System.getenv("APPROOK_DEMO_LDAP_URL");
		if (directoryUrl != null && !directoryUrl.isBlank()) {
			verifyDirectoryBinding(directoryUrl);
		}
		init(RestApiByConfigApp.class, args);
	}

	private static void verifyDirectoryBinding(String directoryUrl) {
		if (!"ldaps".equalsIgnoreCase(java.net.URI.create(directoryUrl).getScheme())) {
			throw new IllegalArgumentException("APPROOK_DEMO_LDAP_URL must use LDAPS");
		}
		try {
			Hashtable<String, String> environment = new Hashtable<>();
			environment.put(Context.INITIAL_CONTEXT_FACTORY, "com.sun.jndi.ldap.LdapCtxFactory");
			environment.put(Context.PROVIDER_URL, directoryUrl);
			environment.put(Context.SECURITY_AUTHENTICATION, "simple");
			environment.put(Context.SECURITY_PRINCIPAL, DemoEnvironment.require("APPROOK_DEMO_LDAP_BIND_DN"));
			environment.put(Context.SECURITY_CREDENTIALS, DemoEnvironment.require("APPROOK_DEMO_LDAP_PASSWORD"));

			DirContext context = new InitialDirContext(environment);
			context.close();
		} catch (Exception e) {
			System.err.println("LDAPS bind example failed (" + e.getClass().getSimpleName() + ")");
		}
	}

	/**
	 * Placeholder for cleanup of a scheduled task.
	 *
	 * @param a scheduled task handle
	 */
	protected static void stop(ScheduledFuture<?> a) {

	}

	@Override
	public void deployed(WiApplication arApplication) {
		((RestAPIApplication) arApplication).addRestController(new TestController());
		((RestAPIApplication) arApplication).webServer().onExceptionCaught(h -> {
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
