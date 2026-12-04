package com.approok.security;

import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.security.user.User;
import com.approok.security.user.UserRepository;

/**
 * Provides runtime context and user lookup for an authentication provider. Extend it when your
 * provider needs its own initialization or token validation and can reuse repository-based
 * credential checks.
 */
public abstract class AbstractAuthProvider implements AuthProvider {

	/** Creates an auth provider with default field values. */
	public AbstractAuthProvider() {
	}

	private Context context;

	private UserRepository userRepository;

	@Override
	public void authenticate(User user, Handler<AsyncResult<User>> handler) {
		AuthProvider.super.authenticate(user, handler);
	}
	

	@Override
	public Context getContext() {
		return context;
	}

	@Override
	public void setContext(Context context) {
		this.context = context;
	}

	@Override
	public UserRepository getUserRepository() {
		return this.userRepository;
	}

	@Override
	public void setUserRepository(UserRepository userRepository) {
		this.userRepository = userRepository;
	}

}
