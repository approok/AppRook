package com.approok.core.worker;

import java.util.function.Supplier;

import com.approok.core.type.QueueEntryStatus;

/**
 * Handle for reporting a worker entry's outcome. Choose one terminal operation after
 * the work finishes. Repeated calls can increment the same counters more than once.
 * @param <T> type of queued entry
 * @author Muharrem Ugurelli
 */

public class QueueWorkerExecution<T extends AbstractQueueEntry> {

	/** Creates a work execution descriptor before a task is assigned. */
	public QueueWorkerExecution() {
	}

	private T queueEntry;

	/** Queue cache. */
	protected QueueWorkerCache<T> mQueueCache;

	private QueueWorkerCache<T> queueCache;
	private QueueWorkerHistorySource.Execution history;

	void observe(Supplier<QueueWorkerHistorySource.Activity> currentActivity) {
		history = new QueueWorkerHistorySource.Execution(currentActivity);
	}

	void observeOutcome(boolean failed) {
		if (history != null) history.finish(failed);
	}

	/**
	 * Creates a queue worker execution from the supplied input.
	 *
	 * @param <T> type of the value handled by this API
	 * @param queueEntry queue entry for this operation
	 * @param queueCache queue cache for this operation
	 * @return the resulting queue worker execution
	 */
	public static <T extends AbstractQueueEntry> QueueWorkerExecution<T> create(T queueEntry, QueueWorkerCache<T> queueCache) {

		QueueWorkerExecution<T> execution = new QueueWorkerExecution<T>();
		execution.setQueueEntry(queueEntry);
		execution.setQueueCache(queueCache);
		return execution;

	}

	/** Marks the entry finished and increments the completed-entry counter. */
	public void finish() {
		observeOutcome(false);
		getQueueCache().getNumberOfFinished().incrementAndGet();
		getQueueCache().setEntryStatus(queueEntry, QueueEntryStatus.FINISHED);
	}
	
	/** Marks the entry failed and increments the failed-entry counter. */
	public void fail() {
		observeOutcome(true);
		getQueueCache().getNumberOfFailed().incrementAndGet();
		getQueueCache().setEntryStatus(queueEntry, QueueEntryStatus.FAILED);
	}

	/** Removes the entry and increments the completed-entry counter. */
	public void release() {
		observeOutcome(false);
		getQueueCache().getNumberOfFinished().incrementAndGet();
		getQueueCache().remove(queueEntry);
	}

	/** {@return the queue entry} */
	public T getQueueEntry() {
		return queueEntry;
	}

	/**
	 * Sets the queue entry.
	 *
	 * @param queueEntry new queue entry
	 */
	public void setQueueEntry(T queueEntry) {
		this.queueEntry = queueEntry;
	}

	/** {@return the queue cache} */
	public QueueWorkerCache<T> getQueueCache() {
		return queueCache;
	}

	/**
	 * Sets the queue cache.
	 *
	 * @param queueCache new queue cache
	 */
	public void setQueueCache(QueueWorkerCache<T> queueCache) {
		this.queueCache = queueCache;
	}
}
