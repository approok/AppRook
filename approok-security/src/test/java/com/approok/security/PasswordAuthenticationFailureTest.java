package com.approok.security;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import com.approok.core.async.AsyncResult;
import com.approok.security.user.AbstractUser;
import com.approok.security.user.User;
import com.approok.security.user.UserRepository;

import io.netty.util.concurrent.DefaultEventExecutor;

class PasswordAuthenticationFailureTest {
	@Test void rejectedLookupInsideAnAcceptedWorkerRemainsAGenericFailure() throws Exception {
		var worker = new AtomicReference<Thread>();
		var user = new AbstractUser() {
			@Override public SecureObject getPassword() {
				worker.set(Thread.currentThread());
				throw new RejectedExecutionException("Synthetic repository detail");
			}
		};
		user.setUserName("fixture");
		var repository = new UserRepository() {
			@Override public void initUsers() { setUsers(List.of(user)); }
		};
		repository.initUsers();
		var provider = new BasicAuthProvider();
		provider.setUserRepository(repository);
		var result = new CompletableFuture<AsyncResult<User>>();
		var loop = new DefaultEventExecutor();
		try {
			String input = UUID.randomUUID().toString();
			loop.execute(() -> provider.authenticate("fixture", input, result::complete));
			var outcome = result.get(10, TimeUnit.SECONDS);
			assertNotNull(worker.get());
			assertFalse(loop.inEventLoop(worker.get()));
			assertTrue(outcome.failed());
			assertInstanceOf(IllegalArgumentException.class, outcome.cause());
			assertEquals("authentication failed", outcome.cause().getMessage());
			assertNull(outcome.cause().getCause());
		} finally {
			loop.shutdownGracefully(0, 2, TimeUnit.SECONDS).sync();
		}
	}
}
