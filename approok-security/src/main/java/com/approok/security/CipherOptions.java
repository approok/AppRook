package com.approok.security;

import java.io.Serializable;

import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;

/**
 * Settings used when constructing a cipher service and configuring its HTTP access.
 * Set the algorithm and transformation before initialization.
 */
public class CipherOptions  implements Serializable  {

	/** Creates a cipher options with its default settings. */
	public CipherOptions() {
	}

	/**
	 * 
	 */
	private static final long serialVersionUID = 1L;
	/** Algorithm name. */
	private String algorithm;
	/** Cipher transformation name. */
	private String transformation;
	private boolean useConfiguredTransformation;
	/** Allow API access. */
	private boolean allowAPIAccess;
	/** Rest API permission. */
	private String restAPIPermission;

	/**
	 * Create a CipherOptions instance with default configuration
	 * <p>
	 * Default properties:
	 * <p>
	 * <code> restAPIPermission = "ADMIN" </code>
	 * <code> algorithm = "RSA" </code>
	 * <code> transformation = "RSA/ECB/PKCS1Padding" </code>
	 * <code> allowAPIAccess = true </code>
	 * 
	 * @return {@link CipherOptions}
	 */
	public static CipherOptions defaultCipherOptions() {

		CipherOptions cipherOptions = new CipherOptions();
		cipherOptions.setAlgorithm("RSA");
		cipherOptions.setTransformation("RSA/ECB/PKCS1Padding");
		cipherOptions.setAllowAPIAccess(true);
		cipherOptions.setRestAPIPermission("ADMIN");
		return cipherOptions;
	}
	
	/**
	 * Maps JSON application settings to cipher configuration.
	 * @param options configuration fields
	 * @return decoded settings
	 */
	public static CipherOptions of(JsonObject options) {
		CipherOptions authOptions = Json.decodeValue(options.encode(), CipherOptions.class);
		return authOptions;
	}

	/**
	 * Get Encryption Algorithm
	 * Default Algorithm is RSA
	 *
	 * @return the algorithm name
	 */
	public String getAlgorithm() {
		return algorithm;
	}

	/**
	 * Selects the key algorithm.
	 * @param algorithm JCA algorithm name
	 */
	public void setAlgorithm(String algorithm) {
		this.algorithm = algorithm;
	}

	/** {@return whether allow API access is set} */
	public boolean isAllowAPIAccess() {
		return allowAPIAccess;
	}

	/**
	 * Sets the allow API access.
	 *
	 * @param allowAPIAccess new allow API access
	 */
	public void setAllowAPIAccess(boolean allowAPIAccess) {
		this.allowAPIAccess = allowAPIAccess;
	}

	/** {@return the rest API permission} */
	public String getRestAPIPermission() {
		return restAPIPermission;
	}

	/**
	 * Sets the rest API permission.
	 *
	 * @param restAPIPermission new rest API permission
	 */
	public void setRestAPIPermission(String restAPIPermission) {
		this.restAPIPermission = restAPIPermission;
	}

	/**
	 * Get Transformation string
	 * <p>
	 * A transformation is a string that describes the operation (or set of operations) to be performed on the given
	 * input, to produce some output.
	 * A transformation always includes the name of a cryptographic algorithm (e.g., AES), and may be followed by a
	 * feedback mode and padding scheme.
	 * <p>
	 * "algorithm/mode/padding" or
	 * "algorithm"
	 * <p>
	 * Default : RSA/ECB/PKCS1Padding
	 * 
	 * @return String
	 */
	public String getTransformation() {
		return transformation;
	}

	/**
	 * Selects the Java cipher transformation used when explicit transformation is enabled.
	 * @param transformation provider-supported JCA transformation
	 */
	public void setTransformation(String transformation) {
		this.transformation = transformation;
	}

	/** {@return whether to use the configured transformation instead of the legacy algorithm lookup} */
	public boolean isUseConfiguredTransformation() {
		return useConfiguredTransformation;
	}

	/**
	 * Enables the configured transformation. The default preserves the legacy algorithm lookup.
	 * @param enabled whether to use the configured transformation
	 */
	public void setUseConfiguredTransformation(boolean enabled) {
		useConfiguredTransformation = enabled;
	}

}
