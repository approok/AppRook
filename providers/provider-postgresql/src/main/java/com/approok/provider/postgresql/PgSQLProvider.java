package com.approok.provider.postgresql;

import com.approok.provider.core.sql.SQLProvider;

/**
 * Asynchronous PostgreSQL implementation of the shared SQL provider. Configure a
 * matching connection pool before submitting queries, updates or transactions.
 */
public class PgSQLProvider extends SQLProvider {

	/** Creates a pg SQL provider with default field values. */
	public PgSQLProvider() {
	}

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

	@Override
	public String generateSeekQuery(String query, long offset, long fetchSize) {
		try {
			StringBuilder stringBuilder = new StringBuilder();
			stringBuilder.append("select wilabsLimitedQuery.* from ( ").append(query)
					.append(" ) wilabsLimitedQuery  LIMIT ").append(fetchSize).append(" OFFSET ").append(offset);
			return stringBuilder.toString();
		} catch (Exception e) {
			e.printStackTrace();
			throw e;
		}
	}

}
