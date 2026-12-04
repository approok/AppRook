package com.approok.app;

import com.approok.core.app.WiApplication;
import com.approok.core.json.JsonObject;


/**
 * Base class for a configuration-driven application. Subclass it with an accessible no-argument
 * constructor and implement its lifecycle callbacks. Launch the subclass with
 * {@link #init(Class, String[])}. The launcher stores its initializer in a static field, so use one
 * configuration-driven launch at a time.
 */
public abstract class AbstractApplication implements Application {

	private JsonObject config;

	private static ApplicationInitializer applicationInitializer;

	private WiApplication application;

	/** Creates the wrapper before configuration and runtime construction. */
	public AbstractApplication() {

	}

	/**
	 * Reflectively instantiates the subclass and starts the configuration pipeline. The launcher
	 * uses the first declared constructor, so declare only an accessible no-argument constructor.
	 * Use {@code -c --f path/to/config.json} to load a configuration file. Launch failures are
	 * printed to standard error. Runtime build and deploy failures are passed to the lifecycle hook.
	 *
	 * @param appType lifecycle subclass to instantiate
	 * @param args startup arguments
	 */
	public static void init(Class<? extends AbstractApplication> appType, String[] args) {
		try {
			
			AbstractApplication application = (AbstractApplication) appType.getDeclaredConstructors()[0].newInstance();
			applicationInitializer = new ApplicationInitializer(args, application);
			applicationInitializer.init();

		} catch (Exception e) {
			e.printStackTrace();
		}

	}

	/**
	 * Returns the launcher initializer shared by wrapper instances.
	 *
	 * @return current initializer, or {@code null} before launch
	 */
	@Override
	public ApplicationInitializer getApplicationInitializer() {
		return applicationInitializer;
	}

	/**
	 * Returns the expanded startup configuration.
	 *
	 * @return live configuration object, or {@code null} before assignment
	 */
	public JsonObject getConfig() {
		return config;
	}

	/**
	 * Retains the provided configuration by reference for later lifecycle steps.
	 *
	 * @param config configuration to retain
	 */
	public void setConfig(JsonObject config) {
		this.config = config;
	}

	/**
	 * Returns the runtime stored after construction.
	 *
	 * @return runtime, or {@code null} before a successful build
	 */
	public WiApplication getApplication() {
		return application;
	}

	/**
	 * Stores the runtime for lifecycle hooks and deployment.
	 *
	 * @param application constructed runtime
	 */
	public void setApplication(WiApplication application) {
		this.application = application;
	}

}
