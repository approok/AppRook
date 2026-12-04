package com.approok.core.app;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.cluster.ClusterNode;

import java.util.List;

/** Lifecycle contract implemented by applications managed by the runtime. */
public interface ApplicationSpi {

	/**
	 * Receives the node list reported by a topology change.
	 *
	 * @param nodes nodes reported by the topology observer
	 */
	public void topologyCahanged(List<ClusterNode> nodes);

	/**
	 * Stops this application spi.
	 *
	 * @param handler callback that receives the completion outcome
	 */
	public void stop(Handler<AsyncResult<Void>> handler);

}
