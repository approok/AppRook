package com.approok.security;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

import org.junit.jupiter.api.Test;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonObject;
import com.approok.security.type.SecureObjectType;
import com.approok.security.user.AbstractUser;
import com.approok.security.user.User;
import com.approok.security.user.UserRepository;

import io.netty.util.concurrent.DefaultEventExecutor;

class PasswordMigrationTest {
	private final String input = "İğüş-" + UUID.randomUUID();

	private static AbstractUser fromJson(String field, String value) {
		AbstractUser user = new AbstractUser() {};
		user.initFromJson(new JsonObject().put("id", "synthetic-id").put("userName", "fixture")
				.put("wrongLoginAttempts", 0).put(field, value));
		return user;
	}

	private static String legacyDigest(String candidate) throws Exception {
		// Historical records used the writer JVM's default charset.
		return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(candidate.getBytes(Charset.defaultCharset())));
	}

	private static UserRepository memory(User... records) {
		UserRepository repo = new UserRepository() { public void initUsers() {} };
		repo.setUsers(List.of(records));
		repo.setLegacyPasswordUpgradeUntil(Instant.now().plusSeconds(60));
		return repo;
	}

	private static BasicAuthProvider provider(UserRepository repo) {
		BasicAuthProvider provider = new BasicAuthProvider();
		provider.setUserRepository(repo);
		return provider;
	}

	private static AsyncResult<User> login(UserRepository repo, String candidate) throws Exception {
		var result = new CompletableFuture<AsyncResult<User>>();
		provider(repo).authenticate("fixture", candidate, result::complete);
		return result.get(10, TimeUnit.SECONDS);
	}

	@Test void jsonSetupUsesIndependentSaltsAndReloadsWithoutRehashing() throws Exception {
		SecureObject first = fromJson("password", input).getPassword();
		SecureObject second = fromJson("password", input).getPassword();
		String[] fields = first.getValueAsString().split("\\$");
		assertEquals(List.of("pbkdf2-sha256", "v1", "600000"), List.of(fields[0], fields[1], fields[2]));
		assertFalse(fields[3].equals(second.getValueAsString().split("\\$")[3]));
		byte[] salt = Base64.getDecoder().decode(fields[3]);
		assertEquals(16, salt.length);
		var spec = new PBEKeySpec(input.toCharArray(), salt, 600_000, 256);
		try {
			assertTrue(MessageDigest.isEqual(Base64.getDecoder().decode(fields[4]),
					SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded()));
		} finally {
			spec.clearPassword();
		}
		User reloaded = fromJson("passwordVerifier", first.getValueAsString());
		assertTrue(first.getValueAsString().equals(reloaded.getPassword().getValueAsString()));
		assertTrue(login(memory(reloaded), input).succeeded());
		assertTrue(login(memory(reloaded), UUID.randomUUID().toString()).failed());
		assertTrue(second.equals(input));
	}

	@Test void rejectsUnknownMalformedAndAmbiguousFormats() throws Exception {
		String current = SecureObject.pbkdf2(input).getValueAsString();
		for (String invalid : List.of(current.replace("$v1$", "$v2$"), current.replace("600000", "999999999"),
				current + "x", "md5$short", legacyDigest(input))) {
			assertThrows(IllegalArgumentException.class, () -> fromJson("passwordVerifier", invalid));
			assertFalse(new SecureObject(invalid, SecureObjectType.PBKDF2).equals(input));
		}
		assertThrows(IllegalArgumentException.class, () -> new AbstractUser() {}.initFromJson(
				new JsonObject().put("password", input).put("passwordVerifier", current)));
		// A digest-shaped bootstrap input is still treated as plaintext.
		String shaped = legacyDigest(input);
		assertTrue(fromJson("password", shaped).getPassword().equals(shaped));
	}

	@Test void legacyMd5AcceptsTheOriginalPasswordInBothRepresentations() throws Exception {
		String password = "synthetic-example-caf\u00e9-kay\u0131t";
		String digest = legacyDigest(password);
		var programmatic = new SecureObject(digest, SecureObjectType.MD5);
		var tagged = fromJson("passwordVerifier", "md5$" + digest).getPassword();
		assertEquals(digest, SecureObject.md5(password).getValueAsString());

		for (SecureObject verifier : List.of(programmatic, tagged)) {
			assertEquals(digest, verifier.getValueAsString());
			assertTrue(verifier.equals(password));
			assertFalse(verifier.equals(password + "-different"));
			assertFalse(verifier.equals(null));
		}
	}

	@Test void legacyMd5KeepsRejectingMalformedAndNoncanonicalDigests() throws Exception {
		String password = "synthetic-example-caf\u00e9-kay\u0131t";
		String digest = legacyDigest(password);
		String uppercase = digest.toUpperCase(Locale.ROOT);
		for (String invalid : List.of(uppercase, "", digest.substring(1), digest + "0",
				"\u00e9" + digest.substring(1))) {
			assertFalse(new SecureObject(invalid, SecureObjectType.MD5).equals(password));
			assertThrows(IllegalArgumentException.class, () -> fromJson("passwordVerifier", "md5$" + invalid));
		}
		assertFalse(new SecureObject(null, SecureObjectType.MD5).equals(password));
		assertThrows(ClassCastException.class, () -> new SecureObject(17, SecureObjectType.MD5).equals(password));
	}

	@Test void memoryUpgradesOnlyTheMatchingLegacyRecordOnce() throws Exception {
		User other = fromJson("passwordVerifier", "md5$" + legacyDigest(UUID.randomUUID().toString()));
		User user = fromJson("passwordVerifier", "md5$" + legacyDigest(input));
		other.setUserName("other-fixture");
		UserRepository repo = memory(other, user);
		SecureObject before = user.getPassword();
		assertTrue(login(repo, UUID.randomUUID().toString()).failed());
		assertSame(before, user.getPassword());
		assertSame(user, login(repo, input).result());
		SecureObject upgraded = user.getPassword();
		assertEquals(SecureObjectType.PBKDF2, upgraded.getType());
		assertEquals(SecureObjectType.MD5, other.getPassword().getType());
		assertSame(user, login(repo, input).result());
		assertSame(upgraded, user.getPassword());
		assertTrue(login(repo, upgraded.getValueAsString()).failed());
		var replay = new CompletableFuture<AsyncResult<User>>();
		provider(repo).authenticate(user, replay::complete);
		assertTrue(replay.get(10, TimeUnit.SECONDS).failed());
	}

	@Test void simultaneousMemoryLoginsCommitOneUpgrade() throws Exception {
		User user = fromJson("passwordVerifier", "md5$" + legacyDigest(input));
		var ready = new CyclicBarrier(2);
		var writes = new AtomicInteger();
		UserRepository repo = new UserRepository() {
			@Override public void initUsers() {}
			@Override public void compareAndSetPassword(User matched, SecureObject expected, SecureObject replacement,
					Handler<AsyncResult<User>> handler) {
				try {
					ready.await(5, TimeUnit.SECONDS);
				} catch (Exception e) {
					handler.handle(Future.failedFuture(e));
					return;
				}
				super.compareAndSetPassword(matched, expected, replacement, outcome -> {
					if (outcome.result() != null) writes.incrementAndGet();
					handler.handle(outcome);
				});
			}
		};
		repo.setUsers(List.of(user));
		repo.setLegacyPasswordUpgradeUntil(Instant.now().plusSeconds(60));
		try (var threads = Executors.newFixedThreadPool(2)) {
			var first = threads.submit(() -> login(repo, input));
			var second = threads.submit(() -> login(repo, input));
			assertTrue(first.get(10, TimeUnit.SECONDS).succeeded());
			assertTrue(second.get(10, TimeUnit.SECONDS).succeeded());
		}
		assertEquals(1, writes.get());
		assertEquals(SecureObjectType.PBKDF2, user.getPassword().getType());
	}

	/** Returns a detached user for every lookup, just as a database adapter would. */
	private static class ExternalStore extends UserRepository {
		String row;
		SecureObjectType format = SecureObjectType.MD5;
		int writes;
		Runnable beforeWrite = () -> {};
		boolean writable = true;

		ExternalStore(String digest) {
			row = digest;
			setLegacyPasswordUpgradeUntil(Instant.now().plusSeconds(60));
		}
		@Override public void initUsers() {}
		@Override public void getUserByUserName(String name, Handler<AsyncResult<User>> handler) {
			User user = new AbstractUser() {};
			user.setId("synthetic-id");
			user.setUserName("fixture");
			user.setPassword(new SecureObject(row, format));
			handler.handle(Future.succeededFuture(user.getUserName().equals(name) ? user : null));
		}
		@Override public boolean supportsPasswordUpgrade(User user) { return writable || super.supportsPasswordUpgrade(user); }
		@Override public synchronized void compareAndSetPassword(User user, SecureObject expected,
				SecureObject replacement, Handler<AsyncResult<User>> handler) {
			beforeWrite.run();
			if (!user.getId().equals("synthetic-id") || format != expected.getType() || !row.equals(expected.getValueAsString())) {
				handler.handle(Future.succeededFuture(null));
				return;
			}
			row = replacement.getValueAsString();
			format = replacement.getType();
			writes++;
			getUserByUserName(user.getUserName(), handler);
		}

		void replaceWith(String encoded) {
			row = encoded;
			format = SecureObjectType.PBKDF2;
		}
	}

	@Test void externalStoreCommitsOnceAndVerifiesFreshlyLoadedRows() throws Exception {
		ExternalStore repo = new ExternalStore(legacyDigest(input));
		assertTrue(login(repo, UUID.randomUUID().toString()).failed());
		assertEquals(0, repo.writes);
		User first = login(repo, input).result();
		assertEquals(SecureObjectType.PBKDF2, first.getPassword().getType());
		assertEquals(1, repo.writes);
		User reloaded = login(repo, input).result();
		assertNotSame(first, reloaded);
		assertTrue(first.getPassword().getValueAsString().equals(reloaded.getPassword().getValueAsString()));
		assertTrue(login(repo, UUID.randomUUID().toString()).failed());
		assertEquals(1, repo.writes);
	}

	@Test void readOnlyExternalStoreRejectsLegacyRows() throws Exception {
		ExternalStore repo = new ExternalStore(legacyDigest(input));
		repo.writable = false;
		assertTrue(login(repo, input).failed());
		assertTrue(login(repo, UUID.randomUUID().toString()).failed());
		assertEquals(0, repo.writes);
	}

	@Test void competingResetWinsAndInvalidatesTheStaleLogin() throws Exception {
		ExternalStore repo = new ExternalStore(legacyDigest(input));
		String newInput = UUID.randomUUID().toString();
		String reset = SecureObject.pbkdf2(newInput).getValueAsString();
		repo.beforeWrite = () -> repo.replaceWith(reset);
		assertTrue(login(repo, input).failed());
		assertEquals(0, repo.writes);
		assertTrue(login(repo, newInput).succeeded());
	}

	@Test void concurrentUpgradeWithSameInputAcceptsTheFreshRow() throws Exception {
		ExternalStore repo = new ExternalStore(legacyDigest(input));
		String alreadyUpgraded = SecureObject.pbkdf2(input).getValueAsString();
		repo.beforeWrite = () -> repo.replaceWith(alreadyUpgraded);
		assertEquals(SecureObjectType.PBKDF2, login(repo, input).result().getPassword().getType());
		assertEquals(0, repo.writes);
	}

	@Test void failedExternalWriteKeepsTheLegacyRowAvailableForRetry() throws Exception {
		ExternalStore repo = new ExternalStore(legacyDigest(input));
		repo.beforeWrite = () -> { throw new IllegalStateException("Synthetic write failure"); };
		assertTrue(login(repo, input).failed());
		assertEquals(0, repo.writes);
		repo.beforeWrite = () -> {};
		assertTrue(login(repo, input).succeeded());
		assertEquals(1, repo.writes);
	}

	@Test void rejectedCredentialFormatsAndUnknownUsersReturnTheSameFailure() throws Exception {
		User user = fromJson("password", input);
		UserRepository repo = memory(user);
		assertSame(user, login(repo, input).result());
		var wrong = login(repo, UUID.randomUUID().toString());
		var absent = login(memory(), input);
		assertTrue(wrong.failed());
		assertTrue(absent.failed());
		assertEquals("authentication failed", wrong.cause().getMessage());
		assertEquals(wrong.cause().getMessage(), absent.cause().getMessage());
		for (SecureObject unsupported : List.of(new SecureObject(input.hashCode(), SecureObjectType.HASHED),
				SecureObject.base64(input), SecureObject.customFromEncoded(input, value -> value, value -> value))) {
			user.setPassword(unsupported);
			assertEquals("authentication failed", login(repo, input).cause().getMessage());
		}
		var hashed = new SecureObject(input.hashCode(), SecureObjectType.HASHED);
		assertFalse(hashed.equals(input));
		assertFalse(SecureObject.base64(input).equals(input));
	}

	@Test void disabledOrExpiredMigrationRejectsAnOtherwiseMatchingRecord() throws Exception {
		User user = fromJson("passwordVerifier", "md5$" + legacyDigest(input));
		SecureObject original = user.getPassword();
		UserRepository repo = memory(user);
		repo.setLegacyPasswordUpgradeUntil(null);
		assertEquals("authentication failed", login(repo, input).cause().getMessage());
		repo.setLegacyPasswordUpgradeUntil(Instant.EPOCH);
		assertEquals("authentication failed", login(repo, input).cause().getMessage());
		assertSame(original, user.getPassword());
	}

	@Test void duplicateAccountRecordsAreRejected() throws Exception {
		var user = fromJson("password", input);
		var duplicate = fromJson("password", input);
		assertEquals("authentication failed", login(memory(user, duplicate), input).cause().getMessage());
	}

	@Test void nettyVerificationRunsOffLoopAndReturnsToTheCallerLoop() throws Exception {
		User user = fromJson("password", input);
		var worker = new AtomicReference<Thread>();
		user.setPassword(new SecureObject(user.getPassword().getValueAsString(), SecureObjectType.PBKDF2) {
			@Override public boolean equals(String candidate) {
				worker.set(Thread.currentThread());
				return super.equals(candidate);
			}
		});
		BasicAuthProvider provider = provider(memory(user));
		var result = new CompletableFuture<Boolean>();
		DefaultEventExecutor loop = new DefaultEventExecutor();
		try {
			loop.execute(() -> provider.authenticate("fixture", input, outcome ->
					result.complete(outcome.succeeded() && loop.inEventLoop() && !loop.inEventLoop(worker.get()))));
			assertTrue(result.get(10, TimeUnit.SECONDS));
		} finally {
			loop.shutdownGracefully(0, 2, TimeUnit.SECONDS).sync();
		}
	}
}
