package com.approok.cache;

import java.io.Serializable;

/**
 * Generic Entry for {@link Cache} value
 *
 *
 * @author muharrem ugurelli
 *
 * @param <V> cached or stored value type
 */
public class QueueEntry<V> implements Serializable {

	/** Creates an empty queue entry whose sequence and value can be assigned later. */
	public QueueEntry() {
	}

	private static final long serialVersionUID = 6415266280121681027L;

	/*
	 * The sequence number. To know the caching order of the entry
	 */
	/** Queue sequence number. */
	private long seqNum;

	/**
	 * The value of the entry
	 */
	private V value;

	/**
	 * Creates an entry with the supplied sequence number and value.
	 *
	 * @param <V> cached or stored value type
	 * @param seqNum sequence used to order the entry
	 * @param val payload stored in the entry
	 * @return new queue entry
	 */
	public static <V> QueueEntry<V> create(long seqNum, V val) {
		QueueEntry<V> ce = new QueueEntry<V>();
		ce.value = val;
		ce.seqNum = seqNum;
		return ce;
	}

	/**
	 * Get the sequence number of entry
	 *
	 * @return the queue sequence number
	 */
	public long getSeqNum() {
		return seqNum;
	}

	/**
	 * Get value of the entry
	 *
	 * @return the value
	 */
	public V getValue() {
		return value;
	}

	/**
	 * Set value of entry
	 *
	 * @param value new value
	 * @return this queue entry
	 */
	public QueueEntry<V> setValue(V value) {
		this.value = value;
		return this;
	}

}
