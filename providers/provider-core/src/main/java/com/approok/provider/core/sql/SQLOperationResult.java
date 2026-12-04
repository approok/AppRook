package com.approok.provider.core.sql;

import java.io.Serializable;

import com.approok.provider.core.sql.types.ExecutionStatus;

/**
 * Carries execution status, affected-row count, elapsed time and optional diagnostics.
 * Use it to inspect a mutation or batch step's reported outcome.
 * @author Muharrem Uğurelli / Wizadi
 */

public class SQLOperationResult implements Serializable {

	/** Creates a SQL operation result with default field values. */
	public SQLOperationResult() {
	}

	private static final long serialVersionUID = -3499642228642705907L;
	/** Execution status. */
	private ExecutionStatus executionStatus;
	/** Affected row count. */
	private long affectedRowCount;
	/** Message. */
	private String message;
	/** Duration. */
	private long duration;
	/** Cause. */
	private Throwable cause;
	/** Batch number. */
	private long batchNumber;

	/**
	 * Creates a SQL operation result from the supplied input.
	 *
	 * @param status status for this operation
	 * @param affectedRowCount affected row count for this operation
	 * @param message message text
	 * @param duration duration for this operation
	 * @param batchNumber batch number for this operation
	 * @param cause underlying failure
	 * @return the resulting SQL operation result
	 */
	public static SQLOperationResult create(ExecutionStatus status, long affectedRowCount, String message,
			long duration, long batchNumber, Throwable cause) {
		SQLOperationResult operationResult = new SQLOperationResult();
		operationResult.setBatchNumber(batchNumber);
		operationResult.setExecutionStatus(status);
		operationResult.setAffectedRowCount(affectedRowCount);
		operationResult.setMessage(message);
		operationResult.setDuration(duration);
		operationResult.setCause(cause);
		return operationResult;
	}

	/**
	 * Creates a SQL operation result from the supplied input.
	 *
	 * @param status status for this operation
	 * @param affectedRowCount affected row count for this operation
	 * @param message message text
	 * @param duration duration for this operation
	 * @return the resulting SQL operation result
	 */
	public static SQLOperationResult create(ExecutionStatus status, long affectedRowCount, String message,
			long duration) {
		return SQLOperationResult.create(status, affectedRowCount, message, duration, -1, null);
	}

	/**
	 * Creates a SQL operation result from the supplied input.
	 *
	 * @param status status for this operation
	 * @param affectedRowCount affected row count for this operation
	 * @param message message text
	 * @param duration duration for this operation
	 * @param batchNumber batch number for this operation
	 * @return the resulting SQL operation result
	 */
	public static SQLOperationResult create(ExecutionStatus status, long affectedRowCount, String message,
			long duration, long batchNumber) {
		return SQLOperationResult.create(status, affectedRowCount, message, duration, batchNumber, null);
	}

	/** {@return the execution status} */
	public ExecutionStatus getExecutionStatus() {
		return executionStatus;
	}

	/**
	 * Sets the execution status.
	 *
	 * @param executionStatus new execution status
	 */
	public void setExecutionStatus(ExecutionStatus executionStatus) {
		this.executionStatus = executionStatus;
	}

	/** {@return the affected row count} */
	public long getAffectedRowCount() {
		return affectedRowCount;
	}

	/**
	 * Sets the affected row count.
	 *
	 * @param affectedRowCount new affected row count
	 */
	public void setAffectedRowCount(long affectedRowCount) {
		this.affectedRowCount = affectedRowCount;
	}

	/** {@return the message} */
	public String getMessage() {
		return message;
	}

	/**
	 * Sets the message.
	 *
	 * @param message new message
	 */
	public void setMessage(String message) {
		this.message = message;
	}

	/** {@return the duration} */
	public long getDuration() {
		return duration;
	}

	/**
	 * Sets the duration.
	 *
	 * @param duration new duration
	 */
	public void setDuration(long duration) {
		this.duration = duration;
	}

	/** {@return the cause} */
	public Throwable getCause() {
		return cause;
	}

	/**
	 * Sets the cause.
	 *
	 * @param cause new cause
	 */
	public void setCause(Throwable cause) {
		this.cause = cause;
	}

	/** {@return the batch number} */
	public long getBatchNumber() {
		return batchNumber;
	}

	/**
	 * Sets the batch number.
	 *
	 * @param batchNumber new batch number
	 */
	public void setBatchNumber(long batchNumber) {
		this.batchNumber = batchNumber;
	}

}
