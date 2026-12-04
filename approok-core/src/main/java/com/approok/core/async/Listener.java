package com.approok.core.async;

import java.util.ArrayList;

/**
 * Receives one of the two terminal outcomes of a registered future.
 * @param <T> type delivered on success
 * @author muharrem ugurelli
 */
public interface Listener<T> {

	/**
	 * Handles successful completion.
	 * @param value successful value, possibly null
	 */
	void onSuccess(T value);

	/**
	 * Handles unsuccessful completion.
	 * @param failure cause published by the future
	 */
	void onFailure(Throwable failure);

	/**
	 * Notifies each registered listener and reports exceptions thrown by callbacks.
	 *
	 * @param <T> the value type
	 */
	static class Listeners<T> extends ArrayList<Listener<T>> implements Listener<T> {

		/** Creates an empty set of result listeners. */
		public Listeners() {
		}

		private static final long serialVersionUID = 1L;

		@Override
		public void onSuccess(T value) {
			for (int i = 0; i < this.size(); i++) {
				try {
					Listener<T> listener = this.get(i);
					listener.onSuccess(value);
				} catch (RuntimeException e) {
					report(e);
				}
			}

		}

		@Override
		public void onFailure(Throwable failure) {
			for (int i = 0; i < this.size(); i++) {
				try {
					Listener<T> listener = this.get(i);
					listener.onFailure(failure);
				} catch (RuntimeException e) {
					report(e);
				}
			}

		}

		private void report(RuntimeException error) {
			System.getLogger(Listener.class.getName()).log(System.Logger.Level.ERROR,
					"Future listener failed", error);
		}
	}
}
