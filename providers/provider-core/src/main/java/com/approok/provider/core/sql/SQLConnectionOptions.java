package com.approok.provider.core.sql;

import com.approok.provider.core.ConnectionOptions;

/**
 * Describes a JDBC endpoint and its driver settings. Extend it for a database dialect and build
 * the connection URL from the fields that driver expects.
 *
 * @author Muharrem Ugurelli / Wizadi
 */
public abstract class SQLConnectionOptions extends ConnectionOptions {

	/**
	 * 
	 */
	private static final long serialVersionUID = 8616169700922736921L;
	/** Default cache prepared statements. */
	public static final boolean DEFAULT_CACHE_PREPARED_STATEMENTS = false;
	/** Default prepared statement cache maximum size. */
	public static final int DEFAULT_PREPARED_STATEMENT_CACHE_MAX_SIZE = 256;
	/** Default prepared statement cache SQL limit. */
	public static final int DEFAULT_PREPARED_STATEMENT_CACHE_SQL_LIMIT = 2048;

	/** Cache prepared statements. */
	private boolean cachePreparedStatements = DEFAULT_CACHE_PREPARED_STATEMENTS;
	/** Prepared statement cache maximum size. */
	private int preparedStatementCacheMaxSize = DEFAULT_PREPARED_STATEMENT_CACHE_MAX_SIZE;
	/** Prepared statement cache SQL limit. */
	private int preparedStatementCacheSqlLimit = DEFAULT_PREPARED_STATEMENT_CACHE_SQL_LIMIT;

	
	
	/** Creates a SQL connection options with its default settings. */
	public SQLConnectionOptions() {
		
	}
	
	public abstract void buildURL();
	
	/** {@return whether cache prepared statements is set} */
	public boolean isCachePreparedStatements() {
		return cachePreparedStatements;
	}

	/**
	 * Sets the cache prepared statements.
	 *
	 * @param cachePreparedStatements new cache prepared statements
	 */
	public void setCachePreparedStatements(boolean cachePreparedStatements) {
		this.cachePreparedStatements = cachePreparedStatements;
	}

	/** {@return the prepared statement cache maximum size} */
	public int getPreparedStatementCacheMaxSize() {
		return preparedStatementCacheMaxSize;
	}

	/**
	 * Sets the prepared statement cache maximum size.
	 *
	 * @param preparedStatementCacheMaxSize new prepared statement cache maximum size
	 */
	public void setPreparedStatementCacheMaxSize(int preparedStatementCacheMaxSize) {
		this.preparedStatementCacheMaxSize = preparedStatementCacheMaxSize;
	}

	/** {@return the prepared statement cache SQL limit} */
	public int getPreparedStatementCacheSqlLimit() {
		return preparedStatementCacheSqlLimit;
	}

	/**
	 * Sets the prepared statement cache SQL limit.
	 *
	 * @param preparedStatementCacheSqlLimit new prepared statement cache SQL limit
	 */
	public void setPreparedStatementCacheSqlLimit(int preparedStatementCacheSqlLimit) {
		this.preparedStatementCacheSqlLimit = preparedStatementCacheSqlLimit;
	}





}
