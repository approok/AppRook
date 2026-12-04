package com.approok.provider.core.sql.types;


/** Reported lifecycle state of a provider operation, from running to success or failure. */
public enum ExecutionStatus {

	/** Unknown. */
	UNKNOWN,
	/** Success. */
	SUCCESS,
	/** Fail. */
	FAIL,
	/** Running. */
	RUNNING
}
