package com.approok.core.utils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectOutputStream;
import java.lang.annotation.Annotation;
import java.math.BigInteger;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/** Helpers for inspecting annotations and resolving types. */
public class Util {

	/** Creates a general-purpose utility instance. */
	public Util() {
	}
	
	/**
	 * Returns whether the operation succeeded.
	 *
	 * @param <T> type of the value handled by this API
	 * @param type type for this operation
	 * @param annotationType annotation type for this operation
	 * @return whether the operation succeeded
	 * @throws Exception the operation reports an error
	 */
	public static <T> boolean checkClassAnnotation(Class<? extends T> type, Class<? extends T> annotationType)
			throws Exception {
		try {
			if (type.getAnnotations().length > 0) {
				return Arrays.asList(type.getAnnotations()).stream()
						.filter(p -> p.annotationType().getName().equals(annotationType.getTypeName()))
						.collect(Collectors.counting()) > 0;
			} else {
				throw new Exception("Annotation not declared for class :" + type.getTypeName());
			}
		} catch (Exception e) {
			throw e;
		}
	}

	/**
	 * Returns the annotation.
	 *
	 * @param <T> type of the value handled by this API
	 * @param type type for this operation
	 * @param annotationType annotation type for this operation
	 * @return the annotation
	 */
	public static <T> Annotation getAnnotation(Class<? extends T> type, Class<? extends T> annotationType) {
		try {
			List<Annotation> annotations = Arrays.asList(type.getAnnotations()).stream()
					.filter(p -> p.annotationType().getName().equals(annotationType.getTypeName()))
					.collect(Collectors.toList());

			if (annotations.size() > 0) {
				return annotations.get(0);
			} else {
				return null;
			}
		} catch (Exception e) {
			throw e;
		}

	}

	/**
	 * Serializes the supplied object using Java object serialization.
	 *
	 * @param object value to serialize, including its reachable serializable state
	 * @return serialized bytes, or {@code null} if serialization reports an I/O failure
	 */
	public static byte[] objectToBuffer(Object object) {
		try {
			ByteArrayOutputStream bos = new ByteArrayOutputStream();
			ObjectOutputStream oos = new ObjectOutputStream(bos);
			oos.writeObject(object);
			oos.flush();
			return bos.toByteArray();
		} catch (IOException e) {
			e.printStackTrace();
			return null;

		}
	}

	/**
	 * Computes the MD5 digest for compatibility with existing representations.
	 *
	 * @param secret text to digest
	 * @return hexadecimal digest of the supplied text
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
