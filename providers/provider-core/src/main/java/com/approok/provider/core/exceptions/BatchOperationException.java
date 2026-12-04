package com.approok.provider.core.exceptions;



/**
 * Checked failure descriptor carrying the size of a batch operation and the batch number at
 * which processing failed.
 */
public class BatchOperationException extends Exception {

	private final static String DEFAULT_MESSAGE ="An error occurred while processing batch operation";
	
	/** Total number of entries in the operation. */
	private long operationSize;
	/** Number of entries per batch. */
	private long batchSize;
	/** Number of the batch that failed. */
	private long errorBatchNumber;

	/**
	 * Records a batch failure using the default message and the supplied batch number.
	 *
	 * @param operationSize total size of the operation in entries
	 * @param batchSize configured entries per batch
	 * @param errorBatchNumber failing batch number as reported by the caller
	 * @param cause underlying cause, or {@code null} if unavailable
	 */
	public BatchOperationException(long operationSize, long batchSize, long errorBatchNumber,Throwable cause) {
		super(DEFAULT_MESSAGE+" #"+ errorBatchNumber,cause);
		this.operationSize = operationSize;
		this.batchSize = batchSize;
		this.errorBatchNumber = errorBatchNumber; 

	}
	
	/**
	 * Records a batch failure with a caller-supplied message.
	 *
	 * @param message failure message
	 * @param operationSize total size of the operation in entries
	 * @param batchSize configured entries per batch
	 * @param errorBatchNumber failing batch number as reported by the caller
	 * @param cause underlying cause, or {@code null} if unavailable
	 */
	public BatchOperationException(String message,long operationSize, long batchSize, long errorBatchNumber,Throwable cause) {
		super(message,cause);
		this.operationSize = operationSize;
		this.batchSize = batchSize;
		this.errorBatchNumber = errorBatchNumber; 

	}

	/** {@return the total number of entries in the operation} */
	public long getOperationSize() {
		return operationSize;
	}

	/**
	 * Sets the total number of entries in the operation.
	 *
	 * @param operationSize total number of entries in the operation
	 */
	public void setOperationSize(long operationSize) {
		this.operationSize = operationSize;
	}

	/** {@return the number of entries per batch} */
	public long getBatchSize() {
		return batchSize;
	}

	/**
	 * Sets the number of entries per batch.
	 *
	 * @param batchSize number of entries per batch
	 */
	public void setBatchSize(long batchSize) {
		this.batchSize = batchSize;
	}

	/** {@return the number of the batch that failed} */
	public long getErrorBatchNumber() {
		return errorBatchNumber;
	}

	/**
	 * Sets the number of the batch that failed.
	 *
	 * @param errorBatchNumber number of the batch that failed
	 */
	public void setErrorBatchNumber(long errorBatchNumber) {
		this.errorBatchNumber = errorBatchNumber;
	}


	private static final long serialVersionUID = 1L;

}
