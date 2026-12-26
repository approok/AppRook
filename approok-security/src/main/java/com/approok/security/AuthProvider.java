package com.approok.security;

import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.security.type.SecureObjectType;
import com.approok.security.user.User;
import com.approok.security.user.UserRepository;

/**
 * Checks credentials and validates the tokens used by an application. Extend
 * {@link AbstractAuthProvider} to reuse context and user repository wiring in a custom provider.
 * Set both dependencies before initialization.
 *
 * @author Muharrem Ugurelli
 */
public interface AuthProvider {

	/** {@return the provider's configured application context, possibly null before configuration} */
	public Context getContext();

	/**
	 * Supplies the context in which this provider operates.
	 * @param context application runtime
	 */
	public void setContext(Context context);

	/** {@return the configured user repository, possibly null for token-only use} */
	public UserRepository getUserRepository();

	/**
	 * Assigns the repository used for credential authentication.
	 * @param userRepository repository containing credential records
	 */
	public void setUserRepository(UserRepository userRepository);

	/**
	 * Uses the candidate record's username and password text as credentials.
	 * Stored verifiers and reversible OTP material cannot serve as candidate credentials.
	 * @param user candidate containing both credential fields
	 * @param handler receives the matched repository user or a failure
	 */
	default void authenticate(User user, Handler<AsyncResult<User>> handler) {
		try {
			SecureObject candidate = user.getPassword();
			if (candidate == null || candidate.getType() == SecureObjectType.MD5
					|| candidate.getType() == SecureObjectType.PBKDF2 || candidate.getType() == SecureObjectType.HASHED
					|| candidate.getType() == SecureObjectType.BASE64) {
				handler.handle(Future.failedFuture("authentication failed"));
				return;
			}
			authenticate(user.getUserName(), candidate.getValueAsString(), handler);
		} catch (Exception e) {
			handler.handle(Future.failedFuture("authentication failed"));
		}

	}

	/**
	 * Checks credentials against the in-memory user list when present, otherwise queries the
	 * repository by username and checks the returned password representation.
	 * @param userName account name
	 * @param password candidate password text
	 * @param handler receives the matched user or a failure and may run inline
	 */
	default void authenticate(String userName, String password, Handler<AsyncResult<User>> handler) {
		new PasswordAuthentication(getUserRepository(), userName, password).authenticate(handler);
	}

	/**
	 * Initializes provider-specific resources after configuration.
	 * @throws Exception if initialization cannot complete
	 */
	void initProvider() throws Exception;

	/**
	 * Validates an encoded token, if supported by this provider. Inspect the returned token's
	 * validity flag after checking the callback outcome.
	 * @param token encoded token
	 * @param handler receives validation result or failure
	 */
	void verifyToken(String token, Handler<AsyncResult<Token>> handler);

}
