package com.approok.app;

import com.approok.core.app.WiApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonObject;

/**
 * Defines callbacks for a configuration-driven application. Implement them in an
 * {@link AbstractApplication} subclass to prepare configuration, customize the built application,
 * and react when deployment succeeds.
 */
public interface Application {

	/**
	 * Returns the initializer driving configuration, construction and deployment.
	 *
	 * @return the active initializer
	 */
	public ApplicationInitializer getApplicationInitializer();

	/**
	 * Runs after configuration expansion and before runtime construction. Override to inspect or
	 * modify the configuration, then call the inherited implementation to continue startup.
	 *
	 * @param config configuration selected by the startup arguments
	 */
	default void beforeBuild(JsonObject config) {
		getApplicationInitializer().build();
	}

	/**
	 * Runs after the runtime is constructed. Override to install controllers or services that must
	 * be registered before deployment, then call the inherited implementation to deploy it.
	 *
	 * @param microservice constructed runtime
	 */

	default void built(WiApplication microservice) {
		getApplicationInitializer().deploy();
	}

	/**
	 * Receives the deployed runtime. Register application work that needs its running services here.
	 *
	 * @param wiApplication deployed runtime
	 */
	public void deployed(WiApplication wiApplication);

	/**
	 * Stops application-owned work and then stops the runtime. Finish pending cleanup before calling
	 * {@link WiApplication#stopApplication(Handler)} with the completion handler.
	 *
	 * @param handler receives shutdown success or failure
	 */
	public void stop(Handler<AsyncResult<Void>> handler);

	/**
	 * Handles a reported runtime construction or deployment failure.
	 *
	 * @param exception failure reported by the initializer
	 */
	public void onBuildException(Throwable exception);

}
