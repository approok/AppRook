package com.approok.core.cluster.discovery;

import com.approok.core.Context;

/** Default discovery-side service for maintaining and distributing the event bus consumer registry. */
public class DefaultEventBusRegistryService extends AbstractEvetBusRegistryService {

	/**
	 * Creates an event bus registry service with the supplied context.
	 *
	 * @param context context for this operation
	 */
	public DefaultEventBusRegistryService(Context context) {
		super(context);
	}

}
