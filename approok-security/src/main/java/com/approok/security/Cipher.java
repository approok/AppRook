package com.approok.security;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.security.Key;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.cert.Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

import javax.crypto.BadPaddingException;
import javax.crypto.IllegalBlockSizeException;
import javax.crypto.NoSuchPaddingException;

import com.approok.core.utils.FileUtil;

/**
 * Service for initializing a JCA cipher and using its configured key material.
 * Initialize the algorithm and transformation before calling the data methods. The
 * wrapper holds mutable cipher state and should be confined to one caller at a time.
 * @author Muharrem Uğurelli
 */
public class Cipher {

	private javax.crypto.Cipher mCipher;
	private KeyPairGenerator keyPairGenerator;
	private KeyPair keyPair;
	private Certificate certificate;
	private String algorithm;
	private String transformation;

	/** Creates an uninitialized cipher wrapper. Call an initialization method before encrypting or decrypting. */
	public Cipher() {

	}

	/** {@return a new cipher wrapper to configure and initialize} */
	public static Cipher create() {
		return new Cipher();
	}

	/**
	 * Loads public and private keys from files. Loading failures are logged and can leave
	 * the key pair unset. Initialize the cipher before operating on data.
	 * @param publicKeyFile public key file
	 * @param privateKeyFile private key file
	 * @param algorithm key factory algorithm
	 */
	public Cipher(File publicKeyFile, File privateKeyFile, String algorithm) {
		try {
			this.setKeyPair(new KeyPair(Cipher.publicKeyFromFile(publicKeyFile, algorithm), Cipher.privateKeyFromFile(privateKeyFile, algorithm)));
		} catch (Exception e) {
			e.printStackTrace();
		}

	}

	/**
	 * Uses the supplied key pair. Initialize the cipher before encrypting or decrypting.
	 * @param keyPair caller-supplied key pair
	 */
	public Cipher(KeyPair keyPair) {
		this.keyPair = keyPair;

	}

	/**
	 * Retains a certificate for encryption. Initialize the cipher before use.
	 * @param certificate certificate supplying the public key
	 */
	public Cipher(Certificate certificate) {
		setCertificate(certificate);
	}

	/**
	 * Initializes the cipher using the algorithm argument. The transformation argument
	 * is stored for configuration. Optional generation uses a 2048-bit key pair.
	 * @param algorithm JCA algorithm and cipher lookup name
	 * @param transformation stored transformation setting
	 * @param autoGenerateKeypair whether to generate and install a key pair
	 * @return this cipher, or null when algorithm or padding lookup fails
	 */
	public Cipher init(String algorithm, String transformation, boolean autoGenerateKeypair) {

		try {
			setTransformation(transformation);
			setAlgorithm(algorithm);
			mCipher = javax.crypto.Cipher.getInstance(algorithm);
			if (autoGenerateKeypair) {
				setKeyPairGenerator(KeyPairGenerator.getInstance(algorithm));
				keyPairGenerator.initialize(2048);
				setKeyPair(keyPairGenerator.generateKeyPair());
			}
			return this;

		} catch (NoSuchAlgorithmException e) {
			e.printStackTrace();
		} catch (NoSuchPaddingException e) {
			e.printStackTrace();
		}
		return null;
	}

	/**
	 * Initializes the cipher using an algorithm and stores the certificate.
	 * @param algorithm JCA cipher lookup name
	 * @param certificate certificate to use for public-key operations
	 * @return this cipher, or null when cipher lookup fails
	 */
	public Cipher init(String algorithm, Certificate certificate) {
		try {
			setAlgorithm(algorithm);
			setCertificate(certificate);
			mCipher = javax.crypto.Cipher.getInstance(getAlgorithm());
			return this;
		} catch (NoSuchAlgorithmException e) {
			e.printStackTrace();
		} catch (NoSuchPaddingException e) {
			e.printStackTrace();
		}
		return null;

	}
	
	/**
	 * Initializes the cipher and clears the stored certificate.
	 * @param algorithm JCA cipher lookup name
	 * @return this cipher, or null when cipher lookup fails
	 */
	public Cipher init(String algorithm) {
		try {
			setAlgorithm(algorithm);
			setCertificate(null);
			mCipher = javax.crypto.Cipher.getInstance(getAlgorithm());
			return this;
		} catch (NoSuchAlgorithmException e) {
			e.printStackTrace();
		} catch (NoSuchPaddingException e) {
			e.printStackTrace();
		}
		return null;

	}

	/** {@return the public key} */
	public PublicKey getPublicKey() {
		return getKeyPair().getPublic();
	}

	/** {@return the private key} */
	public PrivateKey getPrivateKey() {
		return getKeyPair().getPrivate();
	}

	private byte[] encrypt(byte[] data, PublicKey publicKey, Certificate certificate) {
		try {
			if (certificate == null) {
				mCipher.init(javax.crypto.Cipher.ENCRYPT_MODE, publicKey);
			} else {
				mCipher.init(javax.crypto.Cipher.ENCRYPT_MODE, certificate.getPublicKey());
			}
			return cipherDoFinal(data, 128);
		} catch (Exception e) {
			e.printStackTrace();
			return null;
		}
	}

	/**
	 * Encrypts using the configured public key.
	 * @param data plaintext bytes
	 * @return ciphertext bytes, or null if the underlying cipher operation fails
	 */
	public byte[] encryptWithPublicKey(byte[] data) {
		return encrypt(data, getPublicKey(), null);
	}

	/**
	 * Encrypts using the supplied public key.
	 * @param data plaintext bytes
	 * @param publicKey caller-supplied key
	 * @return ciphertext bytes, or null if the underlying cipher operation fails
	 */
	public byte[] encryptWithPublicKey(byte[] data, PublicKey publicKey) {
		return encrypt(data, publicKey, null);
	}

	/**
	 * Encrypts using the configured certificate's public key.
	 * @param data plaintext bytes
	 * @return ciphertext bytes, or null if the underlying cipher operation fails
	 */
	public byte[] encryptWithCertificate(byte[] data) {

		return encrypt(data, null, getCertificate());

	}

	/**
	 * Encrypts using the supplied certificate's public key.
	 * @param data plaintext bytes
	 * @param certificate caller-supplied certificate
	 * @return ciphertext bytes, or null if the underlying cipher operation fails
	 */
	public byte[] encryptWithCertificate(byte[] data, Certificate certificate) {
		return encrypt(data, null, certificate);
	}

	private byte[] decrypt(byte[] data, PrivateKey privateKey) {
		try {
			mCipher.init(javax.crypto.Cipher.DECRYPT_MODE, privateKey);
			return cipherDoFinal(data, 256);
		} catch (Exception e) {
			e.printStackTrace();
			return null;
		}
	}

	/**
	 * Decrypts using the configured private key.
	 * @param data ciphertext bytes
	 * @return plaintext bytes, or null if the underlying cipher operation fails
	 */
	public byte[] decrypt(byte[] data) {
		return decrypt(data, getKeyPair().getPrivate());
	}

	/**
	 * Decrypts using the configured key pair's private key.
	 * @param data ciphertext bytes
	 * @return plaintext bytes, or null if the underlying cipher operation fails
	 */
	public byte[] decryptWithCertificate(byte[] data) {
		return decrypt(data, getKeyPair().getPrivate());
	}

	/**
	 * Decrypts using a supplied private key.
	 * @param data ciphertext bytes
	 * @param privateKey caller-supplied key
	 * @return plaintext bytes, or null if the underlying cipher operation fails
	 */
	public byte[] decryptWithPrivateKey(byte[] data, PrivateKey privateKey) {
		return decrypt(data, privateKey);
	}

	private byte[] cipherDoFinal(byte[] srcBytes, int segmentSize) throws IllegalBlockSizeException, BadPaddingException, IOException {
		if (segmentSize <= 0)
			throw new RuntimeException("The segment size must be greater than 0");
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		int inputLen = srcBytes.length;
		int offSet = 0;
		byte[] cache;
		int i = 0;

		while (inputLen - offSet > 0) {
			if (inputLen - offSet > segmentSize) {
				cache = mCipher.doFinal(srcBytes, offSet, segmentSize);
			} else {
				cache = mCipher.doFinal(srcBytes, offSet, inputLen - offSet);
			}
			out.write(cache, 0, cache.length);
			i++;
			offSet = i * segmentSize;
		}
		byte[] data = out.toByteArray();
		out.close();
		return data;
	}

	/**
	 * Creates a key pair generator for the requested algorithm and initializes its key size.
	 *
	 * @param algorithm key pair generation algorithm
	 * @param keySize requested key size in bits
	 * @return configured key pair generator
	 */
	public static KeyPairGenerator getkeyPairGeneratorInstance(String algorithm, int keySize) {

		KeyPairGenerator keyPairGenerator = null;
		try {
			keyPairGenerator = KeyPairGenerator.getInstance(algorithm);
			keyPairGenerator.initialize(keySize);
		} catch (NoSuchAlgorithmException e) {
			e.printStackTrace();
		}

		return keyPairGenerator;
	}

	private static Key keyFromFile(File file, String algorithm, int type) throws Exception {

		try {
			String pubData = FileUtil.readFileAsString(file);
			if (type == 1) {
				pubData = pubData.replace("-----BEGIN PUBLIC KEY-----", "");
				pubData = pubData.replace("-----END PUBLIC KEY-----", "");
				pubData = pubData.replaceAll(System.lineSeparator(), "");
				KeyFactory keyFactory = KeyFactory.getInstance(algorithm);
				byte[] pkcs8EncodedBytes = Base64.getDecoder().decode(pubData);
				X509EncodedKeySpec keySpec = new X509EncodedKeySpec(pkcs8EncodedBytes);
				return keyFactory.generatePublic(keySpec);
			} else if (type == 2) {
				pubData = pubData.replace("-----BEGIN PRIVATE KEY-----", "");
				pubData = pubData.replace("-----END PRIVATE KEY-----", "");

				pubData = pubData.replace("-----BEGIN ENCRYPTED PRIVATE KEY-----", "");
				pubData = pubData.replace("-----END ENCRYPTED PRIVATE KEY-----", "");
				pubData = pubData.replaceAll(System.lineSeparator(), "");
				KeyFactory keyFactory = KeyFactory.getInstance(algorithm);
				byte[] pkcs8EncodedBytes = Base64.getDecoder().decode(pubData);
				PKCS8EncodedKeySpec keySpec = new PKCS8EncodedKeySpec(pkcs8EncodedBytes);
				return keyFactory.generatePrivate(keySpec);
			}

			return null;

		} catch (Exception e) {
			throw e;
		}

	}

	/**
	 * Loads a public key from an encoded key file.
	 *
	 * @param file file containing the encoded public key
	 * @param algorithm key factory algorithm
	 * @return decoded public key
	 * @throws Exception the operation reports an error
	 */
	public static PublicKey publicKeyFromFile(File file, String algorithm) throws Exception {

		try {
			return file == null ? null : (PublicKey) Cipher.keyFromFile(file, algorithm, 1);
		} catch (Exception e) {
			throw e;
		}

	}

	/**
	 * Returns the private key from file result.
	 *
	 *
	 * @param file file to read
	 * @param algorithm algorithm name
	 * @return the private key from file result
	 * @throws Exception the operation reports an error
	 */
	public static PrivateKey privateKeyFromFile(File file, String algorithm) throws Exception {
		return file == null ? null : (PrivateKey) Cipher.keyFromFile(file, algorithm, 2);
	}

	/** {@return the key pair generator} */
	public KeyPairGenerator getKeyPairGenerator() {
		return keyPairGenerator;
	}

	/**
	 * Set the {@link KeyPairGenerator}
	 *
	 * @param keyPairGenerator new key pair generator
	 * @return for fluently coding
	 */
	public Cipher setKeyPairGenerator(KeyPairGenerator keyPairGenerator) {
		this.keyPairGenerator = keyPairGenerator;
		return this;
	}

	/** {@return the key pair} */
	public KeyPair getKeyPair() {
		return keyPair;
	}

	/**
	 * Set the {@link KeyPair}
	 *
	 * @param keyPair new key pair
	 * @return for fluently coding
	 */
	public Cipher setKeyPair(KeyPair keyPair) {
		this.keyPair = keyPair;
		return this;
	}

	/** {@return the certificate} */
	public Certificate getCertificate() {
		return certificate;
	}

	/**
	 * Set the {@link Certificate}
	 *
	 * @param certificate certificate
	 * @return for fluently coding
	 */
	public Cipher setCertificate(Certificate certificate) {
		this.certificate = certificate;
		return this;
	}

	/** {@return the algorithm name} */
	public String getAlgorithm() {
		return algorithm;
	}

	/**
	 * Stores the algorithm name for initialization and configuration.
	 * @param algorithm JCA algorithm name
	 * @return this cipher
	 */
	public Cipher setAlgorithm(String algorithm) {
		this.algorithm = algorithm;
		return this;
	}

	/**
	 * Get Transformation string
	 * <p>
	 * A transformation is a string that describes the operation (or set of
	 * operations) to be performed on the given input, to produce some output. A
	 * transformation always includes the name of a cryptographic algorithm (e.g.,
	 * AES), and may be followed by a feedback mode and padding scheme.
	 * <p>
	 * "algorithm/mode/padding" or "algorithm"
	 * <p>
	 * Default : RSA/ECB/PKCS1Padding
	 * 
	 * @return String
	 */
	public String getTransformation() {
		return transformation;
	}

	/**
	 * Set Transformation string
	 * <p>
	 * A transformation is a string that describes the operation (or set of
	 * operations) to be performed on the given input, to produce some output. A
	 * transformation always includes the name of a cryptographic algorithm (e.g.,
	 * AES), and may be followed by a feedback mode and padding scheme.
	 * <p>
	 * "algorithm/mode/padding" or "algorithm"
	 * <p>
	 * Default : RSA/ECB/PKCS1Padding
	 *
	 * @param transformation cipher transformation name
	 * @return for fluently coding
	 */

	public Cipher setTransformation(String transformation) {
		this.transformation = transformation;
		return this;
	}

}
