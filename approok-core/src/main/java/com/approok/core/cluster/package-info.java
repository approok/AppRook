/**
 * Cluster startup, member topology and communication. Use the cluster from the
 * application context after deployment. Register a topology listener for ongoing
 * observations and close its returned registration when finished.
 * {@snippet :
 * import com.approok.core.async.Future;
 * import com.approok.core.cluster.Cluster;
 *
 * static AutoCloseable observe(Cluster cluster) {
 *     return cluster.addTopologyListener((event, node) -> {
 *         System.out.println(event + " " + node.id());
 *         return Future.succeededFuture();
 *     });
 * }
 * }
 */
package com.approok.core.cluster;
