package com.approok.security.user;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;

/** Callback used to propagate a repository mutation to an application-specific store. */
public interface HandlerUserUpdated {

	/**
	 * Receives an already updated user object and reports persistence completion.
	 * @param user modified user record
	 * @param handler completion callback for success or failure
	 */
	public void userUpdated(User user,Handler<AsyncResult<Void>> handler);
}
