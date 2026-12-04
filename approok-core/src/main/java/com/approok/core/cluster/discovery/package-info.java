/**
 * Cluster membership providers and their event bus registries. Configure discovery
 * before deployment. The cluster starts the selected implementation after starting
 * its communication transport.
 * {@snippet :
 * import com.approok.core.cluster.discovery.DiscoveryConfig;
 * import com.approok.core.type.DiscoveryType;
 *
 * var settings = new DiscoveryConfig().setDiscoveryType(DiscoveryType.TCP);
 * }
 */
package com.approok.core.cluster.discovery;
