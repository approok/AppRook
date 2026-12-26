package com.approok.security;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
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
			Thread.ofPlatform().daemon().name("approok-password-", 0).factory(),
			(task, executor) -> { throw new WorkerRejected(); });

	// Only the executor can signal admission failure. Repository failures stay generic.
	private static final class WorkerRejected extends RuntimeException {}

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
			handler.handle(error == null ? Future.succeededFuture(user) : Future.failedFuture(loginFailure(error)));
		}, caller == null ? INLINE : caller);
	}

	private static RuntimeException loginFailure(Throwable error) {
		Throwable cause = error instanceof CompletionException ? error.getCause() : error;
		if (cause instanceof WorkerRejected) {
			return new RejectedExecutionException("Password verification temporarily unavailable");
		}
		return failed();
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
					.filter(user -> userName != null && Objects.equals(user.getUserName(), userName)).toList());
		}
		var found = new CompletableFuture<User>();
		try {
			repository.getUserByUserName(userName, outcome -> found.complete(outcome.succeeded() ? outcome.result() : null));
		} catch (RuntimeException e) {
			found.complete(null);
		}
		return found.thenApply(user -> user == null || userName == null || !userName.equals(user.getUserName())
				? List.of() : List.of(user));
	}

	/**
	 * Records the verified account and password representation.
	 */
	private record Match(User user, SecureObject expected, SecureObject replacement) {}

	private Match match(List<User> users, boolean upgrade) {
		User user = users.size() == 1 ? users.getFirst() : null;
		SecureObject expected = user == null ? null : user.getPassword();
		if (password != null && expected != null && expected.getType() == SecureObjectType.PBKDF2
				&& expected.value instanceof String encoded && Pbkdf2Password.valid(encoded)) {
			if (expected.equals(password)) {
				return new Match(user, expected, null);
			}
			throw failed();
		}

		Pbkdf2Password.consumeVerificationWork(password);
		Instant deadline = repository.getLegacyPasswordUpgradeUntil();
		if (upgrade && password != null && deadline != null && Instant.now().isBefore(deadline)
				&& expected != null && expected.getType() == SecureObjectType.MD5
				&& expected.value instanceof String && repository.supportsPasswordUpgrade(user)
				&& expected.equals(password)) {
			return new Match(user, expected, SecureObject.pbkdf2(password));
		}
		throw failed();
	}

	private CompletableFuture<User> finish(Match match) {
		if (match.replacement() == null) {
			return CompletableFuture.completedFuture(match.user());
		}
		Instant deadline = repository.getLegacyPasswordUpgradeUntil();
		if (deadline == null || !Instant.now().isBefore(deadline)) {
			return CompletableFuture.failedFuture(failed());
		}
		var committed = new CompletableFuture<User>();
		repository.compareAndSetPassword(match.user(), match.expected(), match.replacement(),
				outcome -> complete(committed, outcome));
		// A simultaneous login or reset won the write. Verify the current record once.
		return committed.thenCompose(user -> user == null ? attempt(false) : CompletableFuture.completedFuture(user));
	}

	private static IllegalArgumentException failed() {
		return new IllegalArgumentException("authentication failed");
	}

	private static void complete(CompletableFuture<User> target, AsyncResult<User> outcome) {
		if (outcome.succeeded()) {
			target.complete(outcome.result());
		} else {
			target.completeExceptionally(outcome.cause());
		}
	}
}
