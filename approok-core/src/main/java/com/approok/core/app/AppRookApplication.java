package com.approok.core.app;

/**
 * Base type for AppRook applications. Concrete applications such as
 * {@link EventBusApplication} share the deployment and shutdown lifecycle
 * defined by {@link WiApplication}.
 */
public abstract class AppRookApplication extends WiApplication {

	private static final long serialVersionUID = 1L;

	/**
	 * Creates an application with the supplied name and runtime configuration.
	 * @param name application name
	 * @param config configuration for execution pools and services
	 */
	protected AppRookApplication(String name, AppRookConfig config) {
		super(name, config);
	}

	// Supports the existing EventBusApplication constructor that accepts WiLabsConfig.
	AppRookApplication(String name, WiLabsConfig config) {
		super(name, config);
	}
}
