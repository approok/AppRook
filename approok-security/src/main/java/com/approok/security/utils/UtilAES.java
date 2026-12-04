package com.approok.security.utils;

import java.security.InvalidAlgorithmParameterException;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.KeySpec;

import javax.crypto.BadPaddingException;
import javax.crypto.Cipher;
import javax.crypto.IllegalBlockSizeException;
import javax.crypto.KeyGenerator;
import javax.crypto.NoSuchPaddingException;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Stateful wrapper around JCA symmetric cipher operations. Use separate instances for
 * concurrent calls. The caller selects the transformation and supplies the required key
 * and parameters.
 * @author muharem ugurelli
 */
public class UtilAES {

	/** Creates an util AES with default field values. */
	public UtilAES() {
	}

	/** Default key factor algorithm. */
	public static final String DEFAULT_KEY_FACTOR_ALGORITHM = "PBKDF2WithHmacSHA256";

	/** AES cbc pkcs5 padding. */
	public static final String AES_CBC_PKCS5Padding = "AES/CBC/PKCS5Padding";
	/** Cipher. */
	protected Cipher mCipher;

	/**
	 * Creates a helper with a Java cipher for the supplied transformation. Use the helper on one thread at a time.
	 *
	 * @param algorithm cipher transformation name
	 * @return helper that retains the initialized cipher object
	 * @throws Exception the requested transformation is unavailable
	 */
	public static UtilAES create(String algorithm) throws Exception {
		try {
			UtilAES utilAES = new UtilAES();
			utilAES.mCipher = Cipher.getInstance(algorithm);
			return utilAES;
		} catch (Exception e) {
			e.printStackTrace();
			throw e;
		}

	}

	/**
	 * Encrypts the supplied bytes using the cipher created by the factory and the supplied IV.
	 *
	 * @param algorithm legacy argument retained in the method signature
	 * @param input plaintext bytes
	 * @param key encryption key
	 * @param iv initialization vector
	 * @return encrypted bytes
	 * @throws NoSuchPaddingException the requested padding is unavailable
	 * @throws NoSuchAlgorithmException the requested algorithm is unavailable
	 * @throws InvalidAlgorithmParameterException the cipher rejects the initialization vector
	 * @throws InvalidKeyException the cipher rejects the key
	 * @throws BadPaddingException the cipher cannot apply its configured padding
	 * @throws IllegalBlockSizeException the input length is incompatible with the cipher configuration
	 */
	public byte[] encrypt(String algorithm, byte[] input, SecretKey key, IvParameterSpec iv)
			throws NoSuchPaddingException, NoSuchAlgorithmException, InvalidAlgorithmParameterException,
			InvalidKeyException, BadPaddingException, IllegalBlockSizeException {
		mCipher.init(Cipher.ENCRYPT_MODE, key, iv);
		byte[] encoded = mCipher.doFinal(input);
		return encoded;
	}

	/**
	 * Encrypts the supplied bytes with a generated IV. The result contains the ciphertext.
	 *
	 * @param algorithm legacy argument retained in the method signature
	 * @param input plaintext bytes
	 * @param key encryption key
	 * @return encrypted bytes
	 * @throws Exception the operation reports an error
	 */
	public byte[] encrypt(String algorithm, byte[] input, SecretKey key) throws Exception {
		try {
			mCipher.init(Cipher.ENCRYPT_MODE, key, UtilAES.generateIv());
			byte[] encoded = mCipher.doFinal(input);
			return encoded;
		} catch (Exception e) {
			throw e;
		}
	}

	/**
	 * Decrypts bytes using the cipher created by the factory and the supplied key and IV.
	 *
	 * @param algorithm legacy argument retained in the method signature
	 * @param input ciphertext bytes
	 * @param key decryption key
	 * @param ivParameterSpec initialization vector used for encryption
	 * @return decrypted bytes
	 * @throws Exception the operation reports an error
	 */
	public byte[] decrypt(String algorithm, byte[] input, SecretKey key,IvParameterSpec ivParameterSpec) throws Exception {

		mCipher.init(Cipher.DECRYPT_MODE, key, ivParameterSpec);
		byte[] buff = mCipher.doFinal(input);
		return buff;
	}

	/**
	 * Generate a 256 bit AES by the given password and salt
	 *
	 * @param password password material used for key derivation
	 * @param salt salt text encoded with the platform default character encoding
	 * @return derived AES key
	 * @throws NoSuchAlgorithmException the requested algorithm is unavailable
	 * @throws InvalidKeySpecException the key factory rejects the derivation parameters
	 */
	public static SecretKey generateKey(String password, String salt)
			throws NoSuchAlgorithmException, InvalidKeySpecException {

		SecretKeyFactory factory = SecretKeyFactory.getInstance(DEFAULT_KEY_FACTOR_ALGORITHM);
		KeySpec spec = new PBEKeySpec(password.toCharArray(), salt.getBytes(), 65536, 256);
		SecretKey secret = new SecretKeySpec(factory.generateSecret(spec).getEncoded(), "AES");
		return secret;
	}

	/**
	 * Generate a AES key with in the given size
	 *
	 * @param size must be 128,192 or 256
	 * @return randomly generated AES key
	 * @throws NoSuchAlgorithmException the requested algorithm is unavailable
	 * @throws InvalidKeySpecException the operation reports {@code InvalidKeySpecException}
	 */
	public static SecretKey generateKey(int size) throws NoSuchAlgorithmException, InvalidKeySpecException {
		KeyGenerator keyGenerator = KeyGenerator.getInstance("AES");
		keyGenerator.init(size);
		SecretKey key = keyGenerator.generateKey();
		return key;
	}

	/**
	 * Generate an initialization vector (IV).
	 * <p>
	 * Size -> 16
	 *
	 * @return initialization vector containing 16 random bytes
	 */
	public static IvParameterSpec generateIv() {
		byte[] iv = new byte[16];
		new SecureRandom().nextBytes(iv);
		return new IvParameterSpec(iv);
	}
	
	
}
