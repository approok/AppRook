package com.approok.core.worker;

import java.io.Serializable;

/** Serializable summary of a queue worker's current load. */
public class QueueWorkerLoadInfo implements Serializable {

	private static final long serialVersionUID = 1L;
	/** Time. */
	private long time;
	/** Number of new entries. */
	private long numberOfNewEntries;
	/** Number of in process entries. */
	private long numberOfInProcessEntries;
	/** Number of finished entries. */
	private long numberOfFinishedEntries;
	/** Number of failed entries. */
	private long numberOfFailedEntries;

	/** Creates a queue worker load info with no entries supplied. */
	public QueueWorkerLoadInfo() {

	}

	/**
	 * Creates a queue worker load info from the supplied input.
	 *
	 * @param news news for this operation
	 * @param inProcess in process for this operation
	 * @param finished finished for this operation
	 * @param failed failed for this operation
	 * @param time time for this operation
	 * @return the resulting queue worker load info
	 */
	public static QueueWorkerLoadInfo create(long news, long inProcess, long finished, long failed, long time) {
		QueueWorkerLoadInfo loadInfo = new QueueWorkerLoadInfo();
		loadInfo.setTime(time);
		loadInfo.setNumberOfNewEntries(news);
		loadInfo.setNumberOfInProcessEntries(inProcess);
		loadInfo.setNumberOfFinishedEntries(finished);
		loadInfo.setNumberOfFailedEntries(failed);
		return loadInfo;
	}

	/** {@return the time} */
	public long getTime() {
		return time;
	}

	/**
	 * Sets the time.
	 *
	 * @param time new time
	 */
	public void setTime(long time) {
		this.time = time;
	}

	/** {@return the number of in process entries} */
	public long getNumberOfInProcessEntries() {
		return numberOfInProcessEntries;
	}

	/**
	 * Sets the number of in process entries.
	 *
	 * @param numberOfInProcessEntries new number of in process entries
	 */
	public void setNumberOfInProcessEntries(long numberOfInProcessEntries) {
		this.numberOfInProcessEntries = numberOfInProcessEntries;
	}

	/** {@return the number of finished entries} */
	public long getNumberOfFinishedEntries() {
		return numberOfFinishedEntries;
	}

	/**
	 * Sets the number of finished entries.
	 *
	 * @param numberOfFinishedEntries new number of finished entries
	 */
	public void setNumberOfFinishedEntries(long numberOfFinishedEntries) {
		this.numberOfFinishedEntries = numberOfFinishedEntries;
	}

	/** {@return the number of failed entries} */
	public long getNumberOfFailedEntries() {
		return numberOfFailedEntries;
	}

	/**
	 * Sets the number of failed entries.
	 *
	 * @param numberOfFailedEntries new number of failed entries
	 */
	public void setNumberOfFailedEntries(long numberOfFailedEntries) {
		this.numberOfFailedEntries = numberOfFailedEntries;
	}

	/** {@return the number of new entries} */
	public long getNumberOfNewEntries() {
		return numberOfNewEntries;
	}

	/**
	 * Sets the number of new entries.
	 *
	 * @param numberOfNewEntries new number of new entries
	 */
	public void setNumberOfNewEntries(long numberOfNewEntries) {
		this.numberOfNewEntries = numberOfNewEntries;
	}

}
