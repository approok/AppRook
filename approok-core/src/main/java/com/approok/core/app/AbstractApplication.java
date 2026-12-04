package com.approok.core.app;

import com.approok.core.Context;
import com.approok.core.cluster.Cluster;

/** Base context for application implementations. */
public abstract class AbstractApplication extends Context {
	
	private static final long serialVersionUID = 7761535601748116802L;
	/** Cluster. */
	private Cluster cluster;

	/**
	 * Creates an application with the supplied runtime configuration.
	 * @param appRookConfig runtime configuration for this operation
	 */
	public AbstractApplication(AppRookConfig appRookConfig) {
		super(appRookConfig);
	}
	
	/**
	 * Creates an application with the supplied runtime configuration.
	 *
	 * @param wiLabsConfig runtime configuration for this operation
	 * @deprecated Use {@link #AbstractApplication(AppRookConfig)} for new configurations.
	 */
	@Deprecated
	public AbstractApplication(WiLabsConfig wiLabsConfig) {
		super(wiLabsConfig);
	}

	/** {@return the cluster} */
	public Cluster getCluster() {
		return cluster;
	}

	/**
	 * Sets the cluster.
	 *
	 * @param cluster new cluster
	 */
	public void setCluster(Cluster cluster) {
		this.cluster = cluster;
	}


}
