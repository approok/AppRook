package com.approok.security;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Objects;
import java.util.regex.Pattern;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/** Version 1 password verifier. Only the supported work factor reaches the KDF. */
final class Pbkdf2Password {
	private static final int ITERATIONS = 600_000;
	private static final int SALT_BYTES = 16;
	private static final int KEY_BITS = 256;
	private static final String PREFIX = "pbkdf2-sha256$v1$" + ITERATIONS + "$";
	private static final Pattern FORMAT = Pattern.compile(Pattern.quote(PREFIX)
			+ "([A-Za-z0-9+/]{22}==)\\$([A-Za-z0-9+/]{43}=)");
	private static final SecureRandom RANDOM = new SecureRandom();
	private static final byte[] DUMMY_SALT = new byte[SALT_BYTES];

	private Pbkdf2Password() {}

	static String encode(String password) {
		byte[] salt = new byte[SALT_BYTES];
		RANDOM.nextBytes(salt);
		Base64.Encoder encoder = Base64.getEncoder();
		return PREFIX + encoder.encodeToString(salt) + "$" + encoder.encodeToString(derive(password, salt));
	}

	static boolean valid(String encoded) {
		return encoded != null && FORMAT.matcher(encoded).matches();
	}

	/** Applies the current verifier cost when there is no usable PBKDF2 record. */
	static void consumeVerificationWork(String password) {
		Arrays.fill(derive(password == null ? "" : password, DUMMY_SALT), (byte) 0);
	}

	static boolean matches(String password, String encoded) {
		var fields = FORMAT.matcher(encoded);
		if (password == null || !fields.matches()) {
			return false;
		}
		byte[] salt = Base64.getDecoder().decode(fields.group(1));
		byte[] expected = Base64.getDecoder().decode(fields.group(2));
		return MessageDigest.isEqual(expected, derive(password, salt));
	}

	private static byte[] derive(String password, byte[] salt) {
		char[] chars = Objects.requireNonNull(password, "Missing password").toCharArray();
		PBEKeySpec spec = new PBEKeySpec(chars, salt, ITERATIONS, KEY_BITS);
		Arrays.fill(chars, '\0');
		try {
			return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException("PBKDF2 password derivation failed", e);
		} finally {
			spec.clearPassword();
		}
	}
}
