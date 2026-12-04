package com.approok.app;


import java.util.List;

import com.approok.core.cluster.ClusterNode;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;

/**
 * Callback shape for application topology and shutdown notifications. The configuration-driven
 * initializer dispatches its own {@link Application} hooks.
 */
public interface ApplicationSpi {
	
	/**
	 * Receives the nodes supplied by a topology observer.
	 *
	 * @param nodes nodes reported for the topology change
	 */
	public void topologyCahanged(List<ClusterNode> nodes);
	
	/**
	 * Requests application component shutdown.
	 *
	 * @param handler receives shutdown completion or failure
	 */
	public void stop(Handler<AsyncResult<Void>> handler);
	
	
	
}
