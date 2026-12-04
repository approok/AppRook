package com.approok.core.async;

import com.approok.core.Context;


/**
 * Base future that retains the context supplied by a subclass.
 *
 * @param <T> the value type
 */
abstract class AbstractFuture<T> implements Future<T> {

	protected final Context context;

	public AbstractFuture(Context context) {
		this.context = context;
	}

}
