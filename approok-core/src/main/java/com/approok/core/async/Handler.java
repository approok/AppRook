package com.approok.core.async;

/**
 * A callback for receiving one value per invocation. Pass a lambda or implement
 * {@link #handle(Object)} to process the value. The API that calls the handler controls the thread
 * and whether it can call the handler again.
 *
 * @param <E> type passed to the callback
 * @author muharrem ugurelli
 */
@FunctionalInterface
public interface Handler<E> {

	/**
	 * Processes the supplied event on the invoking thread.
	 * @param event payload supplied by the caller
	 */
	public void handle(E event);
}
