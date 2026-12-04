package com.approok.provider.core;

import com.approok.core.Context;

/**
 * Associates a backend with its AppRook runtime. Implement a backend-specific provider interface
 * to add another service, and attach the runtime before using its logging or scheduling.
 *
 * @author Muharrem Uğurelli /
 */
public interface DataSourceProvider {

	/** {@return the associated runtime context, possibly null when unset} */
	public Context getContext();

	/**
	 * Associates the provider with a runtime.
	 * @param context owning application context
	 */
	public void setContext(Context context);


}
