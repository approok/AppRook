package com.approok.provider.mssql;

import com.approok.provider.core.sql.SQLProvider;

/**
 * Asynchronous SQL Server implementation of the shared SQL provider. Configure a
 * matching connection pool before submitting queries, updates or transactions.
 */
public class MsSQLProvider extends SQLProvider {

	/** Creates an in milliseconds SQL provider with default field values. */
	public MsSQLProvider() {
	}

	@Override
	public String generateLimittedQuery(String query, long fetchSize) {
		try {
			StringBuilder stringBuilder = new StringBuilder();
			stringBuilder.append(query).append(" OFFSET ").append(0).append(" ROWS FETCH NEXT ").append(fetchSize)
					.append(" ROWS ONLY ");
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
			stringBuilder.append(query).append(" OFFSET ").append(offset).append(" ROWS FETCH NEXT ").append(fetchSize)
					.append(" ROWS ONLY ");
			return stringBuilder.toString();
		} catch (Exception e) {
			e.printStackTrace();
			throw e;
		}
	}

}
