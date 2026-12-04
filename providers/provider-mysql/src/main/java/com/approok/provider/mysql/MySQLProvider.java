package com.approok.provider.mysql;

import com.approok.provider.core.sql.SQLProvider;

/**
 * Asynchronous MySQL implementation of the shared SQL provider. Configure a
 * matching connection pool before submitting queries, updates or transactions.
 */
public class MySQLProvider extends SQLProvider {

	/** Creates a my SQL provider with default field values. */
	public MySQLProvider() {
	}

	/**
	 * Wraps a query in a derived table with a row limit.
	 * @param query trusted select statement valid inside a derived table
	 * @param fetchSize maximum rows to return
	 * @return composed SQL text
	 */
	@Override
	public String generateLimittedQuery(String query, long fetchSize) {
		try {
			StringBuilder stringBuilder = new StringBuilder();
			stringBuilder.append("select wilabsLimitedQuery.* from ( ").append(query)
					.append(" ) wilabsLimitedQuery  LIMIT ").append(fetchSize);
			return stringBuilder.toString();
		} catch (Exception e) {
			e.printStackTrace();
			throw e;
		}
	}

	/**
	 * Wraps a query in a derived table and applies an offset and row limit.
	 * @param query trusted select statement valid inside a derived table
	 * @param offset rows to skip
	 * @param fetchSize maximum rows to return
	 * @return composed SQL text
	 */
	@Override
	public String generateSeekQuery(String query, long offset, long fetchSize) {
		try {
			StringBuilder stringBuilder = new StringBuilder();
			stringBuilder.append("select wilabsLimitedQuery.* from ( ").append(query)
					.append(" ) wilabsLimitedQuery  LIMIT ").append(offset).append(" , ").append(fetchSize);
			return stringBuilder.toString();
		} catch (Exception e) {
			e.printStackTrace();
			throw e;
		}
	}



}
