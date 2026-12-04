package com.approok.log;

import com.approok.security.user.UserRepository;

/**
 * Logger-specific user repository extension point. Supply users and roles when enabling
 * role-based logger routes.
 */
public class LoggerUserRepository extends UserRepository {

	/** Creates a logger user repository with no entries supplied. */
	public LoggerUserRepository() {
	}

	/** Leaves the repository unchanged. Applications can override the hook to populate it. */
	@Override
	public void initUsers() {

	}

}
