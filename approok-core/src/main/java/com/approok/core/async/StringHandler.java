package com.approok.core.async;

/**
 * Transforms a string event into the reply expected by its caller.
 * @param <E> retained generic parameter, independent of the string input and output
 * @author muharrem ugurelli
 */
public interface StringHandler<E> {

	/**
	 * Handles one string and supplies its reply.
	 * @param event input string
	 * @return the handler's reply
	 */
	String handle(String event);
}
