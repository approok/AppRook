package com.approok.web.log;

import java.util.List;

import com.approok.core.json.JsonObject;
import com.approok.core.worker.AbstractQueueEntry;

/** Queue entry retaining a batch of JSON log records for delivery to the HTTP collector. */
public class WebLogRequestQueueEntry extends AbstractQueueEntry {

	/** Creates a web log request queue entry with no entries supplied. */
	public WebLogRequestQueueEntry() {
	}

	private static final long serialVersionUID = 1L;

	// private Promise<Void> promise;
	/** Logs. */
	private List<JsonObject> logs;

	/** {@return the logs} */
	public List<JsonObject> getLogs() {
		return logs;
	}

	/**
	 * Sets the logs.
	 *
	 * @param logs new logs
	 */
	public void setLogs(List<JsonObject> logs) {
		this.logs = logs;
	}

}
