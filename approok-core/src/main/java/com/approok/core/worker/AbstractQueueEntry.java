package com.approok.core.worker;

import com.approok.core.type.QueueEntryStatus;
import com.approok.core.utils.AppRookUUID;

import java.io.Serializable;

/** Base serializable entry passed through a queue worker. */
public abstract class AbstractQueueEntry implements Serializable {

	private static final long serialVersionUID = 1L;
	/** Identifier. */
	private String id;
	/** Status. */
	private QueueEntryStatus status;
	/** Time. */
	private long time;
	/** Order. */
	private long order;

	/** Value. */
	private Object val;

	/**
	 * Creates a queue entry from the supplied input.
	 *
	 *
	 * @param val value to use
	 * @return the resulting queue entry impl
	 */
	public static QueueEntryImpl create(Object val) {
		QueueEntryImpl impl = new QueueEntryImpl();
		impl.setVal(val);
		return impl;
	}

	/**
	 * Default constructor method
	 * 
	 */
	public AbstractQueueEntry() {
		setId(AppRookUUID.timeBasedUUID().toString());
		setStatus(QueueEntryStatus.NEW);
		setTime(System.currentTimeMillis());
	}

	/**
	 * Get the unique Id for queue entry The default create method fill
	 * automatically set by the
	 * <p>
	 * <code>AppRookUUID.timeBasedUUID()</code> method
	 *
	 * @return the identifier
	 */
	public String getId() {
		return id;
	}

	/**
	 * Get the unique Id for queue entry The default create method fill
	 * automatically set by the
	 * <p>
	 * <code>AppRookUUID.timeBasedUUID()</code> method
	 *
	 * @param id identifier
	 */
	public void setId(String id) {
		this.id = id;
	}

	/**
	 * Get status
	 * 
	 * @return {@link QueueEntryStatus}
	 */
	public QueueEntryStatus getStatus() {
		return status;
	}

	/**
	 * Get creation time of the queue entry
	 *
	 * @param status new status
	 */
	public void setStatus(QueueEntryStatus status) {
		this.status = status;
	}

	/**
	 * Get creation time of the queue entry The default create method fill
	 * automatically set by the
	 * <p>
	 * <code>System.currentTimeMillis()</code> method
	 *
	 * @return the time
	 */
	public long getTime() {
		return time;
	}

	/**
	 * Set creation time of the queue entry The default create method fill
	 * automatically set by the
	 * <p>
	 * <code>System.currentTimeMillis()</code> method
	 *
	 * @param time new time
	 */
	public void setTime(long time) {
		this.time = time;
	}

	/**
	 * Get the queuing order
	 *
	 * @return the order
	 */
	public long getOrder() {
		return order;
	}

	/**
	 * Set the queuing order
	 *
	 * @param order new order
	 */
	public void setOrder(long order) {
		this.order = order;
	}

	/** {@return the value} */
	public Object getVal() {
		return val;
	}

	/**
	 * Sets the value.
	 *
	 * @param val new value
	 */
	public void setVal(Object val) {
		this.val = val;
	}

}
