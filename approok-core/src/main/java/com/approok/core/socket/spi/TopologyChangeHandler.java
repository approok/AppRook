package com.approok.core.socket.spi;

import com.approok.core.async.Future;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.type.TopologyChangeEventType;

/**
 * Callback for one cluster membership event. The caller determines how to use the
 * returned future. Observers registered through the cluster execute inline.
 */
public interface TopologyChangeHandler {

	 /**
	  * Processes the indicated transition.
	  * @param eventType kind of topology change
	  * @param node affected member
	  * @return an outcome when the caller observes one, otherwise possibly null
	  */
	 public Future<Void> topologyChanged(TopologyChangeEventType eventType,ClusterNode node);
}
