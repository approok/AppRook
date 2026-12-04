package com.approok.security.utils;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Key store loading and legacy digest helpers used by the security providers. */
public class Util {

	/** Creates an util with default field values. */
	public Util() {
	}

	/**
	 * Loads the requested key store from the stream and closes the stream on success.
	 *
	 * @param keyStoreType key store format
	 * @param fileStream stream containing the serialized key store
	 * @param password password used to open the key store
	 * @return loaded key store
	 * @throws Exception the store cannot be loaded or the stream cannot be closed
	 */
	public static KeyStore getKeyStore(String keyStoreType, InputStream fileStream, String password) throws Exception {

		try {
			KeyStore keyStore = KeyStore.getInstance(keyStoreType);
			keyStore.load(fileStream, password.toCharArray());
			fileStream.close();
			return keyStore;
		} catch (Exception e) {
			e.printStackTrace();
			throw e;
		}

	}

	/**
	 * Opens the path and loads the requested key store.
	 *
	 * @param keyStoreType key store format
	 * @param filePath path of the key store
	 * @param password password used to open the key store
	 * @return loaded key store
	 * @throws Exception the path cannot be opened or the key store cannot be loaded
	 */
	public static KeyStore getKeyStore(String keyStoreType, Path filePath, String password) throws Exception {

		try {
			File keyStoreFile = new File(filePath.toString());
			InputStream inputStream = new FileInputStream(keyStoreFile);

			return Util.getKeyStore(keyStoreType, inputStream, password);
		} catch (Exception e) {
			e.printStackTrace();
			throw e;
		}

	}

	/**
	 * Computes the legacy text digest using the platform default character encoding.
	 *
	 * @param secret text to digest
	 * @return 32-character hexadecimal digest
	 */
	public static String generateMD5(String secret) {
		try {

			MessageDigest md = MessageDigest.getInstance("MD5");

			byte[] messageDigest = md.digest(secret.getBytes());

			BigInteger no = new BigInteger(1, messageDigest);

			String hashResult = no.toString(16);
			while (hashResult.length() < 32) {
				hashResult = "0" + hashResult;
			}
			return hashResult;
		}

		catch (NoSuchAlgorithmException e) {
			e.printStackTrace();
			throw new RuntimeException(e);
		}
	}

}
