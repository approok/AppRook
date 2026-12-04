package com.approok.core.worker;

/** Default implementation of a queue worker entry. */
public class QueueEntryImpl extends AbstractQueueEntry {

	/** Creates an empty work-queue entry. */
	public QueueEntryImpl() {
	}

	private static final long serialVersionUID = 6262052584301096109L;

	/** {@return the create} */
	public static QueueEntryImpl create() {
		return new QueueEntryImpl();
	}


}
