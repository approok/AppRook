package com.approok.core;

import com.approok.core.cluster.Cluster;
import com.approok.core.tls.JksConfig;
import com.approok.core.tls.KeyStoreConfig;
import com.approok.core.tls.PfxConfig;

import java.io.Serializable;
import java.nio.file.Path;


/**
 * TLS settings for {@link Cluster} discovery and communication.
 * 
 * @author Muharrem U�urelli
 */
public class SslConfig implements Serializable {

	/** Creates a TLS configuration with its default settings. */
	public SslConfig() {
	}

	private static final long serialVersionUID = -5937508552728913608L;

	/** TLS. */
	private boolean Ssl = false;

	/** Key store alias. */
	private String keyStoreAlias;

	/** Key store file path. */
	private Path keyStoreFilePath;

	/** Key store password. */
	private String keyStorePassword;

	/** Key store type. */
	private String keyStoreType = "JKS";

	/** Trust store file path. */
	private Path trustStoreFilePath;

	/** Trust store password. */
	private String trustStorePassword;

	/** Trust store type. */
	private String trustStoreType = "JKS";

	/** Disabled trust manager. */
	private boolean disabledTrustManager = true;

	/** TLS engine. */
	private String SslEngine = "JDK";

	/**
	 * Create SSLConfiguration with keyStore options, trustStore is disabled
	 *
	 * @param keyStoreFilePath key store file path for this operation
	 * @param keyStorePassword key store password for this operation
	 * @param keyStoreType key store type for this operation
	 * @return the resulting TLS configuration
	 */
	public static SslConfig create(Path keyStoreFilePath, String keyStorePassword, String keyStoreType) {

		SslConfig configuration = new SslConfig();
		configuration.keyStoreFilePath = keyStoreFilePath;
		configuration.keyStorePassword = keyStorePassword;
		configuration.keyStoreType = keyStoreType;
		return configuration;

	}

	/**
	 * Create SSLConfiguration with keyStore and trustStore options
	 *
	 * @param keyStoreFilePath key store file path for this operation
	 * @param keyStorePassword key store password for this operation
	 * @param keyStoreType key store type for this operation
	 * @param trustStoreFilePath trust store file path for this operation
	 * @param trustStorePassword trust store password for this operation
	 * @param trustStoreType trust store type for this operation
	 * @return the resulting TLS configuration
	 */
	public static SslConfig create(Path keyStoreFilePath, String keyStorePassword, String keyStoreType, Path trustStoreFilePath, String trustStorePassword, String trustStoreType) {

		SslConfig configuration = new SslConfig();
		configuration.keyStoreFilePath = keyStoreFilePath;
		configuration.keyStorePassword = keyStorePassword;
		configuration.keyStoreType = keyStoreType;
		configuration.trustStoreFilePath = trustStoreFilePath;
		configuration.trustStorePassword = trustStorePassword;
		configuration.trustStoreType = trustStoreType;
		configuration.disabledTrustManager = false;
		return configuration;

	}

	/** {@return the key store file path} */
	public Path getKeyStoreFilePath() {
		return keyStoreFilePath;
	}

	/**
	 * Sets the key store file path.
	 *
	 * @param keyStoreFilePath new key store file path
	 * @return this TLS configuration
	 */
	public SslConfig setKeyStoreFilePath(Path keyStoreFilePath) {
		this.keyStoreFilePath = keyStoreFilePath;
		return this;
	}

	/** {@return the key store password} */
	public String getKeyStorePassword() {
		return keyStorePassword;
	}

	/**
	 * Sets the key store password.
	 *
	 * @param keyStorePassword new key store password
	 * @return this TLS configuration
	 */
	public SslConfig setKeyStorePassword(String keyStorePassword) {
		this.keyStorePassword = keyStorePassword;
		return this;
	}

	/** {@return the key store type} */
	public String getKeyStoreType() {
		return keyStoreType;
	}

	/**
	 * Sets the key store type.
	 *
	 * @param keyStoreType new key store type
	 */
	public void setKeyStoreType(String keyStoreType) {
		this.keyStoreType = keyStoreType;
	}

	/** {@return the trust store file path} */
	public Path getTrustStoreFilePath() {
		return trustStoreFilePath;
	}

	/**
	 * Sets the trust store file path.
	 *
	 * @param trustStoreFilePath new trust store file path
	 * @return this TLS configuration
	 */
	public SslConfig setTrustStoreFilePath(Path trustStoreFilePath) {
		this.trustStoreFilePath = trustStoreFilePath;
		return this;
	}

	/** {@return the trust store password} */
	public String getTrustStorePassword() {
		return trustStorePassword;
	}

	/**
	 * Sets the trust store password.
	 *
	 * @param trustStorePassword new trust store password
	 * @return this TLS configuration
	 */
	public SslConfig setTrustStorePassword(String trustStorePassword) {
		this.trustStorePassword = trustStorePassword;
		return this;
	}

	/** {@return the trust store type} */
	public String getTrustStoreType() {
		return trustStoreType;
	}

	/**
	 * Sets the trust store type.
	 *
	 * @param trustStoreType new trust store type
	 */
	public void setTrustStoreType(String trustStoreType) {
		this.trustStoreType = trustStoreType;
	}

	/** {@return whether disabled trust manager is set} */
	public boolean isDisabledTrustManager() {
		return disabledTrustManager;
	}

	/**
	 * Sets the disabled trust manager.
	 *
	 * @param disabledTrustManager new disabled trust manager
	 */
	public void setDisabledTrustManager(boolean disabledTrustManager) {
		this.disabledTrustManager = disabledTrustManager;
	}

	/** {@return whether TLS is set} */
	public boolean isSsl() {
		return Ssl;
	}

	/**
	 * Enable or Disable SSL
	 *
	 * @param ssl new TLS
	 * @return this TLS configuration
	 */
	public SslConfig setSsl(boolean ssl) {
		Ssl = ssl;
		return this;
	}

	/** {@return the key store configuration} */
	public KeyStoreConfig getKeyStoreConfig() {
		if (getKeyStoreType().equals("JKS")) {
			return new JksConfig().setKeySotoreFile(keyStoreFilePath).setPassword(keyStorePassword);
		} else if (getKeyStoreType().startsWith("PKCS")) {
			return new PfxConfig().setKeySotoreFile(keyStoreFilePath).setPassword(keyStorePassword);
		}
		throw new RuntimeException("Invalid Key Srote Type ->" + getKeyStoreType());
	}

	/** {@return the TLS engine} */
	public String getSslEngine() {
		return SslEngine;
	}

	/**
	 * Sets the TLS engine.
	 *
	 * @param sslEngine new TLS engine
	 */
	public void setSslEngine(String sslEngine) {
		SslEngine = sslEngine;
	}

	/** {@return the key store alias} */
	public String getKeyStoreAlias() {
		return keyStoreAlias;
	}

	/**
	 * Sets the key store alias.
	 *
	 * @param keyStoreAlias new key store alias
	 */
	public void setKeyStoreAlias(String keyStoreAlias) {
		this.keyStoreAlias = keyStoreAlias;
	}

}
