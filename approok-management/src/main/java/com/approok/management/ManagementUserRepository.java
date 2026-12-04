package com.approok.management;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

import com.approok.core.Context;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.security.SecureObject;
import com.approok.security.type.SecureObjectType;
import com.approok.security.user.UserRepository;

/** Loads the local management administrator from its provisioned verifier file. */
public class ManagementUserRepository extends UserRepository {
	private static final int FORMAT_VERSION = 1;
	private static final String ADMIN_ROLE = "ManagementAdmin";
	static final String ADMIN_AUTHORITY = "role:" + ADMIN_ROLE;
	private final Path file;

	/**
	 * Loads the administrator before the management listener accepts requests.
	 * @param context management application
	 * @param file administrator file
	 */
	public ManagementUserRepository(Context context, Path file) {
		this(context, file, false);
	}

	ManagementUserRepository(Context context, Path file, boolean allowMissing) {
		super(context, null);
		this.file = file.toAbsolutePath().normalize();
		if (allowMissing && Files.notExists(this.file, LinkOption.NOFOLLOW_LINKS)) {
			setUsers(List.of());
		} else {
			initUsers();
		}
	}

	@Override
	public synchronized void initUsers() {
		try {
			JsonObject record = new JsonObject(Files.readString(file));
			if (!Integer.valueOf(FORMAT_VERSION).equals(record.getValue("version"))) {
				throw new IllegalArgumentException("Unsupported management user file version");
			}
			SecureObject verifier = SecureObject.fromPasswordVerifier(record.getString("passwordVerifier"));
			if (verifier.getType() != SecureObjectType.PBKDF2) {
				throw new IllegalArgumentException("The management administrator requires a PBKDF2 verifier");
			}
			ManagementUser admin = new ManagementUser();
			admin.setId(UUID.fromString(record.getString("id")).toString());
			admin.setUserName(validateUserName(record.getString("userName")));
			admin.setPassword(verifier);
			admin.setPermissions(new JsonArray().add(new JsonObject().put("type", "role").put("value", ADMIN_ROLE)));
			setUsers(List.of(admin));
		} catch (IOException | RuntimeException failure) {
			throw new IllegalStateException("Cannot load the management administrator from " + file
					+ ". Run ManagementAdminSetup to create a new administrator file.", failure);
		}
	}

	static void createUserFile(Path path, String userName, char[] password) throws IOException {
		validateUserName(userName);
		if (password.length == 0) {
			throw new IllegalArgumentException("The administrator password is empty");
		}
		JsonObject record = new JsonObject()
				.put("version", FORMAT_VERSION)
				.put("id", UUID.randomUUID().toString())
				.put("userName", userName)
				.put("createdTime", System.currentTimeMillis())
				.put("passwordVerifier", SecureObject.pbkdf2(new String(password)).getValueAsString());
		createPrivateFile(path, record.encode());
	}

	/** Writes complete private data and publishes it atomically at a previously unused path. */
	static void createPrivateFile(Path path, String contents) throws IOException {
		Path file = path.toAbsolutePath().normalize();
		Path directory = Files.createDirectories(file.getParent());
		boolean posix = Files.getFileStore(directory).supportsFileAttributeView("posix");
		Path temporary = posix
				? Files.createTempFile(directory, ".management-", ".tmp",
						PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
				: Files.createTempFile(directory, ".management-", ".tmp");
		try {
			AclFileAttributeView acl = Files.getFileAttributeView(temporary, AclFileAttributeView.class);
			if (acl != null) {
				AclEntry owner = AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(acl.getOwner())
						.setPermissions(EnumSet.allOf(AclEntryPermission.class)).build();
				acl.setAcl(List.of(owner));
			} else if (!posix) {
				throw new IOException("Management credentials require owner-only file permissions");
			}
			Files.writeString(temporary, contents);
			// Publish the completed file atomically and fail if another setup already won.
			Files.createLink(file, temporary);
		} finally {
			Files.deleteIfExists(temporary);
		}
	}

	static String validateUserName(String userName) {
		if (userName == null || userName.isBlank() || userName.indexOf(':') >= 0
				|| userName.codePoints().anyMatch(Character::isISOControl)) {
			throw new IllegalArgumentException("The administrator username is empty or contains an invalid character");
		}
		return userName;
	}
}
