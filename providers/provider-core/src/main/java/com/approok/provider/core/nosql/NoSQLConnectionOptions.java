package com.approok.provider.core.nosql;

import com.approok.provider.core.ConnectionOptions;

/** Backend-specific endpoint and credentials for a non-JDBC provider. */
public abstract class NoSQLConnectionOptions  extends ConnectionOptions {

	/** Creates a no SQL connection options with its default settings. */
	public NoSQLConnectionOptions() {
	}

	/**
	 * 
	 */
	private static final long serialVersionUID = 6097815880053779975L;

	public abstract void buildURL();

	
}
