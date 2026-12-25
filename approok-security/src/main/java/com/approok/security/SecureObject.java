package com.approok.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;

import com.approok.core.async.StringHandler;
import com.approok.security.type.SecureObjectType;
import com.approok.security.utils.Util;

/**
 * Wraps an existing credential representation with the comparison rules for its format.
 * Base64 is reversible and is reserved for OTP material. Legacy Java hashes cannot verify passwords.
 * Use {@link #pbkdf2(String)} to derive a verifier for a new password.
 */
public class SecureObject {

	/** Type. */
	protected SecureObjectType type;

	/** Value. */
	protected Object value;

	/** Handler encode. */
	protected StringHandler<String> handlerEncode;
	/** Handler decode. */
	protected StringHandler<String> handlerDecode;

	/**
	 * Stores an already formatted value.
	 * @param value stored representation selected by the type
	 * @param objectType representation used when obtaining or comparing the value
	 */
	public SecureObject(Object value, SecureObjectType objectType) {
		this.type = objectType == null ? SecureObjectType.PBKDF2 : objectType;
		this.value = value;
	}

	/**
	 * Encodes text in Base64 for storage and retrieval.
	 * @param secret text to encode
	 * @return wrapper for the encoded value
	 */
	public static SecureObject base64(String secret) {
		return new SecureObject(new String(Base64.getEncoder().encode(secret.getBytes())),SecureObjectType.BASE64);
	}

	/**
	 * Wraps the legacy Java string hash representation.
	 * @param secret input text
	 * @return wrapper for the stored integer hash
	 * @deprecated Stored Java hashes are readable for migration and cannot authenticate.
	 */
	@Deprecated
	public static SecureObject hashed(String secret) {
		return new SecureObject(secret.hashCode(), SecureObjectType.HASHED);
	}

	/**
	 * Wraps the legacy MD5 digest representation.
	 * @param secret input text
	 * @return wrapper for the stored digest
	 * @deprecated Use PBKDF2 for new passwords. MD5 is retained for legacy migration only.
	 */
	@Deprecated
	public static SecureObject md5(String secret) {
		return new SecureObject(Util.generateMD5(secret), SecureObjectType.MD5);
	}

	/**
	 * Creates a salted, versioned verifier for a new password.
	 * @param password candidate text
	 * @return wrapper containing the encoded verifier
	 */
	public static SecureObject pbkdf2(String password) {
		return new SecureObject(Pbkdf2Password.encode(password), SecureObjectType.PBKDF2);
	}

	/**
	 * Loads an encoded PBKDF2 verifier or an explicitly tagged legacy {@code md5$} record.
	 * @param encoded stored verifier
	 * @return wrapper for verifying candidates against the record
	 * @throws IllegalArgumentException for a malformed or unsupported record
	 */
	public static SecureObject fromPasswordVerifier(String encoded) {
		if (Pbkdf2Password.valid(encoded)) {
			return new SecureObject(encoded, SecureObjectType.PBKDF2);
		}
		if (encoded != null && encoded.matches("md5\\$[0-9a-f]{32}")) {
			return new SecureObject(encoded.substring(4), SecureObjectType.MD5);
		}
		throw new IllegalArgumentException("Invalid password verifier");
	}

	/** {@return the format associated with the stored value} */
	public SecureObjectType getType() {
		return type;
	}

	/**
	 * Encodes supplied text immediately and retains the handlers for later comparisons.
	 *
	 * @param secret input text to encode
	 * @param handlerEncode encoder to apply to input text
	 * @param handlerDecode decoder retained by this wrapper
	 * @return wrapper containing the encoded value
	 */
	public static SecureObject customFromSecret(String secret, StringHandler<String> handlerEncode, StringHandler<String> handlerDecode) {
		SecureObject secureObject = new SecureObject(secret, SecureObjectType.CUSTOM_FROM_SECRET);
		secureObject.handlerEncode = handlerEncode;
		secureObject.handlerDecode = handlerDecode;
		secureObject.value = handlerEncode.handle(secret);
		return secureObject;
	}

	/**
	 * Wraps an already encoded value with handlers for custom comparison.
	 *
	 * @param encoded previously encoded value
	 * @param handlerEncode encoder retained by this wrapper
	 * @param handlerDecode decoder used to interpret the stored value
	 * @return wrapper containing the supplied encoded value
	 */
	public static SecureObject customFromEncoded(String encoded, StringHandler<String> handlerEncode, StringHandler<String> handlerDecode) {
		SecureObject secureObject = new SecureObject(encoded, SecureObjectType.CUSTOM_FROM_ENCODED);
		secureObject.handlerEncode = handlerEncode;
		secureObject.handlerDecode = handlerDecode;
		secureObject.value = encoded;
		return secureObject;
	}

	/**
	 * Compares candidate text using the configured representation. Java hashes and Base64
	 * always yield false. Password authentication also restricts which formats it accepts.
	 * @param secret candidate text
	 * @return whether the configured comparison matched
	 */
	public boolean equals(String secret) {
		if (secret == null) {
			return false;
		}
		switch (this.type) {
		case CUSTOM_FROM_ENCODED:
			return this.handlerDecode.handle(value.toString()).equals(secret);
		case CUSTOM_FROM_SECRET:
			return this.handlerDecode.handle(value.toString()).equals(secret);
		case HASHED, BASE64:
			return false;
		case MD5: {
			String candidate = Util.generateMD5(secret);
			String stored = (String) this.value;
			return stored != null && stored.length() == candidate.length() && MessageDigest.isEqual(
					candidate.getBytes(StandardCharsets.US_ASCII), stored.getBytes(StandardCharsets.US_ASCII));
		}
		case PBKDF2:
			return value instanceof String encoded && Pbkdf2Password.matches(secret, encoded);
		default:
			return false;
		}
	}

	/** {@return the value in the format selected by the wrapper, such as decoded bytes for Base64} */
	public Object getValue() {

		switch (this.type) {
		case CUSTOM_FROM_ENCODED:
			return this.handlerDecode.handle(value.toString());
		case CUSTOM_FROM_SECRET:
			return value;
		case HASHED:
			return value;
		case MD5:
		case PBKDF2:
			return value;
		case BASE64:
			return Base64.getDecoder().decode(value.toString());
		default:
			return null;
		}
	}

	/** {@return the stored representation rendered as text} */
	public String getValueAsString() {
		return value.toString();
	}

	/**
	 * Parses the stored representation as a decimal integer.
	 * @return the integer value
	 * @throws NumberFormatException if the stored text is not an integer
	 */
	public int getValueAsInt() {
		return Integer.valueOf(value.toString());
	}

}
