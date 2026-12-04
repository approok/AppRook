package com.approok.security;

import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.security.type.SecureObjectType;
import com.approok.security.user.User;
import com.approok.security.user.UserRepository;

import io.netty.util.internal.ThreadExecutorMap;

/** Verifies a repository snapshot and conditionally upgrades the exact record checked. */
final class PasswordAuthentication {
	private static final Executor INLINE = Runnable::run;
	private static final int PARALLELISM = Math.max(1, Runtime.getRuntime().availableProcessors() / 2);
	private static final Executor WORKERS = new ThreadPoolExecutor(PARALLELISM, PARALLELISM,
			0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(64),
			Thread.ofPlatform().daemon().name("approok-password-", 0).factory());

	private final UserRepository repository;
	private final String userName;
	private final String password;

	PasswordAuthentication(UserRepository repository, String userName, String password) {
		this.repository = repository;
		this.userName = userName;
		this.password = password;
	}

	void authenticate(Handler<AsyncResult<User>> handler) {
		Executor caller = ThreadExecutorMap.currentExecutor();
		CompletableFuture<User> result;
		try {
			result = attempt(true);
		} catch (RuntimeException e) {
			result = CompletableFuture.failedFuture(e);
		}
		result.whenCompleteAsync((user, error) -> {
			if (error instanceof CompletionException wrapped) {
				error = wrapped.getCause();
			}
			handler.handle(error == null ? Future.succeededFuture(user) : Future.failedFuture(error));
		}, caller == null ? INLINE : caller);
	}

	private CompletableFuture<User> attempt(boolean upgrade) {
		return candidates().thenCompose(users -> {
			Executor loop = ThreadExecutorMap.currentExecutor();
			return CompletableFuture.supplyAsync(() -> match(users, upgrade), loop == null ? INLINE : WORKERS)
					.thenComposeAsync(this::finish, loop == null ? INLINE : loop);
		});
	}

	private CompletableFuture<List<User>> candidates() {
		List<User> local = repository.getUsers();
		if (local != null) {
			return CompletableFuture.completedFuture(local.stream()
					.filter(user -> user.getUserName().equals(userName)).toList());
		}
		var found = new CompletableFuture<User>();
		repository.getUserByUserName(userName, outcome -> complete(found, outcome));
		return found.thenApply(user -> user == null ? List.of() : List.of(user));
	}

	/**
	 * Records the verified account and password representation.
	 */
	private record Match(User user, SecureObject expected, SecureObject replacement) {}

	private Match match(List<User> users, boolean upgrade) {
		for (User user : users) {
			SecureObject expected = user.getPassword();
			if (expected != null && expected.equals(password)) {
				SecureObject replacement = null;
				if (upgrade && expected.getType() == SecureObjectType.MD5 && repository.supportsPasswordUpgrade(user)) {
					replacement = SecureObject.pbkdf2(password);
				}
				return new Match(user, expected, replacement);
			}
		}
		throw new IllegalArgumentException("User Authentication Failed! UserName: " + userName);
	}

	private CompletableFuture<User> finish(Match match) {
		if (match.replacement() == null) {
			return CompletableFuture.completedFuture(match.user());
		}
		var committed = new CompletableFuture<User>();
		repository.compareAndSetPassword(match.user(), match.expected(), match.replacement(),
				outcome -> complete(committed, outcome));
		// A simultaneous login or reset won the write. Verify the current record once.
		return committed.thenCompose(user -> user == null ? attempt(false) : CompletableFuture.completedFuture(user));
	}

	private static void complete(CompletableFuture<User> target, AsyncResult<User> outcome) {
		if (outcome.succeeded()) {
			target.complete(outcome.result());
		} else {
			target.completeExceptionally(outcome.cause());
		}
	}
}
