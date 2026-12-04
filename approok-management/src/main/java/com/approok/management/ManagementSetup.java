package com.approok.management;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.EnumSet;

import com.approok.core.Context;

/** Owns the one-time setup code for a management administrator file. */
final class ManagementSetup {
	private static final int RANDOM_BYTES = 32;
	private static final int CODE_LENGTH = 43;
	private static final int MAX_USER_NAME_LENGTH = 64;
	private static final EnumSet<PosixFilePermission> OWNER_PERMISSIONS = EnumSet.of(
			PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE);

	private final Context context;
	private final Path userFile;
	private final Path codeFile;
	private final ManagementUserRepository users;
	private volatile byte[] code;

	private ManagementSetup(Context context, Path userFile, Path codeFile,
			ManagementUserRepository users, byte[] code) {
		this.context = context;
		this.userFile = userFile;
		this.codeFile = codeFile;
		this.users = users;
		this.code = code;
	}

	static ManagementSetup prepare(Context context, Path userFile, ManagementUserRepository users) throws IOException {
		Path codeFile = userFile.resolveSibling(userFile.getFileName() + ".setup-code");
		if (users.getUsers().isEmpty()) {
			byte[] code = null;
			try {
				code = loadOrCreateCode(codeFile);
			} catch (IOException failure) {
				if (Files.notExists(userFile, LinkOption.NOFOLLOW_LINKS)) {
					throw failure;
				}
			}
			if (code != null && Files.notExists(userFile, LinkOption.NOFOLLOW_LINKS)) {
				context.logger().info("Management administrator setup code file " + codeFile);
				return new ManagementSetup(context, userFile, codeFile, users, code);
			}
			users.initUsers();
		}
		removeCodeFile(context, codeFile);
		return null;
	}

	boolean isPending() {
		return code != null && users.getUsers().isEmpty();
	}

	boolean matchesCode(String value) {
		byte[] expected = code;
		return expected != null && users.getUsers().isEmpty() && value != null && value.length() == CODE_LENGTH
				&& MessageDigest.isEqual(expected, value.getBytes(StandardCharsets.UTF_8));
	}

	synchronized void createAdministrator(String userName, char[] password) throws IOException {
		if (!isPending()) {
			throw new FileAlreadyExistsException(userFile.toString());
		}
		ManagementUserRepository.validateUserName(userName);
		if (userName.length() > MAX_USER_NAME_LENGTH) {
			throw new IllegalArgumentException("The administrator username must contain at most 64 characters");
		}
		try {
			if (!Files.notExists(userFile, LinkOption.NOFOLLOW_LINKS)) {
				throw new FileAlreadyExistsException(userFile.toString());
			}
			ManagementUserRepository.createUserFile(userFile, userName, password);
		} catch (FileAlreadyExistsException alreadyCreated) {
			complete();
			throw alreadyCreated;
		}
		complete();
	}

	private void complete() {
		users.initUsers();
		code = null;
		removeCodeFile(context, codeFile);
	}

	private static byte[] loadOrCreateCode(Path file) throws IOException {
		if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
			byte[] random = new byte[RANDOM_BYTES];
			new SecureRandom().nextBytes(random);
			try {
				ManagementUserRepository.createPrivateFile(file, Base64.getUrlEncoder().withoutPadding().encodeToString(random));
			} catch (FileAlreadyExistsException concurrentSetup) {
				// The other process owns the code at this path.
			}
		}
		if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || !hasOwnerOnlyPermissions(file)) {
			throw new IOException("Management setup code must be an owner-only regular file " + file);
		}
		try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
			byte[] encoded = input.readNBytes(CODE_LENGTH + 1);
			try {
				if (encoded.length == CODE_LENGTH && Base64.getUrlDecoder().decode(encoded).length == RANDOM_BYTES) {
					return encoded;
				}
			} catch (IllegalArgumentException invalidCode) {
				// The setup code was not valid URL-safe Base64.
			}
			throw new IOException("Invalid management setup code file " + file);
		}
	}

	private static boolean hasOwnerOnlyPermissions(Path file) throws IOException {
		var posix = Files.getFileAttributeView(file, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
		if (posix != null) {
			return OWNER_PERMISSIONS.containsAll(posix.readAttributes().permissions());
		}
		var acl = Files.getFileAttributeView(file, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
		if (acl == null) {
			return false;
		}
		var owner = acl.getOwner();
		return acl.getAcl().stream().noneMatch(entry -> entry.type() == AclEntryType.ALLOW
				&& !entry.principal().equals(owner));
	}

	private static void removeCodeFile(Context context, Path file) {
		try {
			if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
				Files.deleteIfExists(file);
			}
		} catch (IOException | SecurityException failure) {
			context.logger().warn("Could not remove management setup code file " + file);
		}
	}
}
