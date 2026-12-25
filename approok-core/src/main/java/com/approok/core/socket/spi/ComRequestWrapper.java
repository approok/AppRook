package com.approok.core.socket.spi;

import com.approok.core.async.Handler;
import com.approok.core.eventbus.SessionRoute;
import com.approok.core.message.AbstractInteractMessage;

/** Tracks a pending cluster request and its completion callback. */
public class ComRequestWrapper {

	private final java.util.concurrent.atomic.AtomicBoolean completed = new java.util.concurrent.atomic.AtomicBoolean();
	private final String id;
	private final String topic;
	private final Handler<AbstractInteractMessage> handler;
	private final int timeout;
	private final SessionRoute sessionRoute;
	/** Time. */
	protected long time;

	/**
	 * Creates a communication request wrapper with the supplied identifier, topic, handler and timeout.
	 *
	 * @param id identifier
	 * @param topic topic for this operation
	 * @param handler callback for the operation result
	 * @param timeout timeout in milliseconds
	 */
	public ComRequestWrapper(String id, String topic, Handler<AbstractInteractMessage> handler, int timeout) {
		this(id, topic, handler, timeout, null);
	}

	ComRequestWrapper(String id, String topic, Handler<AbstractInteractMessage> handler, int timeout,
			SessionRoute sessionRoute) {
		this.sessionRoute = sessionRoute;
		this.id = id;
		this.topic = topic;
		this.handler = handler;
		this.timeout = timeout;
		this.time = System.currentTimeMillis();

	}

	boolean accepts(AbstractInteractMessage response) {
		return sessionRoute == null || !hasExpired() && sessionRoute.accepts(response);
	}

	/**
	 * Handles the supplied response for this communication request wrapper.
	 *
	 * @param response response for this operation
	 */
	public void handle(AbstractInteractMessage response) {
		if (!completed.compareAndSet(false, true)) return;
        try {
            handler.handle(response);
        } catch (RuntimeException error) {
            System.getLogger(ComRequestWrapper.class.getName()).log(System.Logger.Level.ERROR,
                    "Request callback failed: " + id, error);
        }
		
	}

	/** {@return whether the expired is present} */
	public boolean hasExpired() {
		return (System.currentTimeMillis() - time) > timeout;
	}

	/** {@return the identifier} */
	public String getId() {
		return id;
	}

	/** {@return the handler} */
	public Handler<AbstractInteractMessage> getHandler() {
		return handler;
	}

	/** {@return the timeout} */
	public int getTimeout() {
		return timeout;
	}

	/** {@return the topic} */
	public String getTopic() {
		return topic;
	}

}
