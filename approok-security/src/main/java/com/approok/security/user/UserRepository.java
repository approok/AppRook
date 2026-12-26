package com.approok.security.user;

import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;

import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.security.SecureObject;
import com.approok.security.type.SecureObjectType;

/**
 * Finds users and applies updates to the records used for authentication. Extend it for another
 * account store and supply lookups when the local user list is unavailable. Use its update
 * callback to propagate changes to the backing store.
 */
public abstract class UserRepository {

	private volatile List<User> users;

	private volatile Instant legacyPasswordUpgradeUntil;

	private Context context;

	private String updateCacheAnnounceAddress;

	private SecureObjectType passwordStoreType;

	private HandlerUserUpdated handlerUserUpdated;

	/** Constructs a repository and invokes its {@link #initUsers()} implementation. */
	public UserRepository() {
		initUsers();
	}

	/**
	 * Stores runtime settings. The application initializes the user list separately.
	 * @param context owning runtime
	 * @param updateCacheAnnounceAddress reload topic, or null for no registration
	 */
	public UserRepository(Context context, String updateCacheAnnounceAddress) {
		setContext(context);
		setUpdateCacheAnnounceAddress(updateCacheAnnounceAddress);
	}

	/**
	 * Finds the first matching local user.
	 * @param id account identifier
	 * @param handler receives the user, a lookup failure, or null if the list is absent
	 */
	public void getUserById(String id, Handler<AsyncResult<User>> handler) {

		try {
			if (getUsers() == null) {
				context.logger().warn("WiLbas Auth Service Cache system disabled (getUsers()== null), " + System.lineSeparator()
						+ " To fix this problem you can ovverride getUserById method on your UserRepository");
				handler.handle(Future.succeededFuture(null));
				return;
			}
			List<User> users = getUsers().stream().filter(u -> u.getId().equals(id)).collect(Collectors.toList());
			if (users != null && users.size() > 0) {
				handler.handle(Future.succeededFuture(users.get(0)));
			} else {
				handler.handle(Future.failedFuture("User not found!  id : " + id));
			}
		} catch (Exception e) {
			handler.handle(Future.failedFuture(e));
		}

	}

	/**
	 * Finds the first matching username in the local list.
	 * @param userName account name
	 * @param handler receives the user, a lookup failure, or null if the list is absent
	 */
	public void getUserByUserName(String userName, Handler<AsyncResult<User>> handler) {

		try {
			if (getUsers() != null) {
				List<User> users = getUsers().stream().filter(u -> u.getUserName().equals(userName)).collect(Collectors.toList());
				if (users != null && users.size() > 0) {
					handler.handle(Future.succeededFuture(users.get(0)));
				} else {
					handler.handle(Future.failedFuture("User not found!  userName : " + userName));
				}
			} else {
				context.logger().warn("WiLbas Auth Service Cache system disabled (getUsers()== null), /r/n"
						+ " to fix this problem you can ovverride getUserByUserName method on your UserRepository implementation");
				handler.handle(Future.succeededFuture(null));
			}

		} catch (Exception e) {
			handler.handle(Future.failedFuture(e));
		}

	}

	/**
	 * Selects users according to a string-valued profile attribute.
	 * @param attribute field name
	 * @param value exact value to find
	 * @param handler receives matching users, or null when the local list is absent
	 */
	public void findUserByAtt(String attribute, String value, Handler<AsyncResult<List<User>>> handler) {

		try {
			if (getUsers() != null) {
				List<User> users = getUsers().stream().filter(u -> u.getAttributes().getString(attribute) != null && u.getAttributes().getString(attribute).equals(value))
						.collect(Collectors.toList());
				handler.handle(Future.succeededFuture(users));
			} else {
				context.logger().warn("WiLbas Auth Service Cache system disabled (getUsers()== null), /r/n"
						+ " to fix this problem you can ovverride findUserByAtt method on your UserRepository");
				handler.handle(Future.succeededFuture(null));
			}

		} catch (Exception e) {
			handler.handle(Future.failedFuture(e));
		}

	}

	/**
	 * Stores the key for an existing user whose key is absent. A configured update
	 * callback is consulted after mutating the user object.
	 * @param id account identifier
	 * @param otpKey encoded OTP key
	 * @param handler receives lookup or update outcome
	 */
	public void updateUserOtpKey(String id, String otpKey, Handler<AsyncResult<Void>> handler) {
		try {

			getUserById(id, hndlrGetusr -> {
				if (hndlrGetusr.succeeded()) {
					if (hndlrGetusr.result() != null) {
						if (hndlrGetusr.result().getOtpKey() == null) {
							hndlrGetusr.result().setOtpKey(new SecureObject(otpKey, SecureObjectType.BASE64));

							if (onUserUpdated() != null) {
								onUserUpdated().userUpdated(hndlrGetusr.result(), h -> {
									if (h.succeeded()) {
										handler.handle(Future.succeededFuture());
									} else {
										handler.handle(Future.failedFuture(h.cause()));
									}
								});
							} else {
								handler.handle(Future.succeededFuture());
							}
						} else {
							handler.handle(Future.failedFuture("OTP key already set"));
						}

					} else {
						handler.handle(Future.succeededFuture());
					}

				} else {
					handler.handle(Future.failedFuture(hndlrGetusr.cause()));
				}

			});

		} catch (Exception e) {
			handler.handle(Future.failedFuture(e));
		}
	}

	/**
	 * Sets the counter locally and calls the configured update callback if present.
	 * @param id account identifier
	 * @param val replacement count
	 * @param handler receives lookup or update outcome
	 */
	public void updateUserWrongEntriesAttempts(String id, int val, Handler<AsyncResult<Void>> handler) {
		try {
			getUserById(id, hndlrGetUsr -> {
				if (hndlrGetUsr.succeeded()) {
					if (hndlrGetUsr.result() != null) {
						hndlrGetUsr.result().getWrongLoginAttempts().set(val);
						if (onUserUpdated() != null) {
							onUserUpdated().userUpdated(hndlrGetUsr.result(), h -> {
								if (h.succeeded()) {
									handler.handle(Future.succeededFuture());
								} else {
									handler.handle(Future.failedFuture(h.cause()));
								}
							});
						} else {
							handler.handle(Future.succeededFuture());
						}

					} else {
						handler.handle(Future.succeededFuture());
					}
				} else {
					handler.handle(Future.failedFuture(hndlrGetUsr.cause()));
				}

			});

		} catch (Exception e) {
			handler.handle(Future.failedFuture(e));
		}
	}

	/** Registers a reload callback when the event bus and a reload address are configured. */
	protected void initConsumers() {

		if (getUpdateCacheAnnounceAddress() != null) {
			getContext().eventBus().consumer(getUpdateCacheAnnounceAddress(), runCode -> {
				try {
					initUsers();
				} catch (Exception e) {
					// TODO Error LOG
					e.printStackTrace();
				}
			});
		}

	}

	/** Loads or refreshes the user records from the application's backing source. */
	public abstract void initUsers();

	/** {@return the users} */
	public List<User> getUsers() {
		return users;
	}

	/**
	 * Sets the users.
	 *
	 * @param users new users
	 */
	public synchronized void setUsers(List<User> users) {
		this.users = users;
	}

	/** {@return the deadline for legacy MD5 upgrades, or null when disabled} */
	public Instant getLegacyPasswordUpgradeUntil() {
		return legacyPasswordUpgradeUntil;
	}

	/**
	 * Allows legacy password upgrades until the supplied instant. A null value disables them.
	 * An upgrade requires a successful conditional write of a PBKDF2 verifier.
	 * @param deadline exclusive upgrade deadline
	 */
	public void setLegacyPasswordUpgradeUntil(Instant deadline) {
		this.legacyPasswordUpgradeUntil = deadline;
	}

	/**
	 * Allows upgrades of local records. Persistent repositories (including write-through
	 * caches) should override this and {@link #compareAndSetPassword} together.
	 * Return false for a read-only repository. Accounts with legacy verifiers then need a password reset.
	 * @param user matched user
	 * @return whether this repository can conditionally replace the user's verifier
	 */
	public boolean supportsPasswordUpgrade(User user) {
		return user instanceof AbstractUser && getUsers() != null && onUserUpdated() == null;
	}

	/**
	 * Replaces only the verifier that was actually checked. A backing store must match
	 * the account and expected verifier atomically, then return the committed user.
	 * A successful null result signals a conflict and triggers a fresh lookup.
	 * @param user matched account
	 * @param expected verifier read during authentication
	 * @param replacement newly derived verifier
	 * @param handler receives the committed user, a conflict, or a storage failure
	 */
	public void compareAndSetPassword(User user, SecureObject expected, SecureObject replacement,
			Handler<AsyncResult<User>> handler) {
		User updated = null;
		synchronized (this) {
			List<User> local = getUsers();
			synchronized (user) {
				if (local != null && local.stream().anyMatch(record -> record == user) && user.getPassword() == expected) {
					user.setPassword(replacement);
					updated = user;
				}
			}
		}
		handler.handle(Future.succeededFuture(updated));
	}

	/** {@return the update cache announce address} */
	public String getUpdateCacheAnnounceAddress() {
		return updateCacheAnnounceAddress;
	}

	/**
	 * Sets the update cache announce address.
	 *
	 * @param updateCacheAnnounceAddress new update cache announce address
	 * @return this user repository
	 */
	public UserRepository setUpdateCacheAnnounceAddress(String updateCacheAnnounceAddress) {
		this.updateCacheAnnounceAddress = updateCacheAnnounceAddress;
		return this;
	}

	/** {@return the password store type} */
	public SecureObjectType getPasswordStoreType() {
		return passwordStoreType;
	}

	/**
	 * Sets the password store type.
	 *
	 * @param passwordStoreType new password store type
	 */
	public void setPasswordStoreType(SecureObjectType passwordStoreType) {
		this.passwordStoreType = passwordStoreType;
	}

	/** {@return the hosting AppRook context} */
	public Context getContext() {
		return context;
	}

	/**
	 * Sets the hosting AppRook context.
	 *
	 * @param context hosting AppRook context
	 * @return this user repository
	 */
	public UserRepository setContext(Context context) {
		this.context = context;
		initConsumers();
		return this;
	}

	/** {@return the handler user updated} */
	public HandlerUserUpdated onUserUpdated() {
		return handlerUserUpdated;
	}

	/**
	 * Sets the handler user updated.
	 *
	 * @param handlerUserUpdated handler user updated for this operation
	 */
	public void onUserUpdated(HandlerUserUpdated handlerUserUpdated) {
		this.handlerUserUpdated = handlerUserUpdated;
	}

}
