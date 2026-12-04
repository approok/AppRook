package com.approok.core.tls;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.approok.core.buffer.Buffer;
import io.netty.handler.ssl.SslProvider;

import java.io.File;
import java.io.FileInputStream;
import java.io.Serializable;
import java.nio.file.Path;

/** Common key store settings shared by the supported TLS key store formats. */
public abstract class KeyStoreConfig implements Serializable {

	private static final long serialVersionUID = 8491911186346630822L;
	/** Key sotore file. */
	private Path keySotoreFile;
	/** Type. */
	private String type;
	/** Provider. */
	private SslProvider provider = SslProvider.JDK;
	/** Password. */
	private String password;
	/** Buffer. */
	@JsonIgnore
	private Buffer buffer;
	/** Helper. */
	@JsonIgnore
	private KeyStoreHelper helper;

	/** Creates a key store configuration with its default settings. */
	public KeyStoreConfig() {
	}
	
	/**
	 * Copy constructor
	 *
	 * @param other the options to copy
	 */
	protected KeyStoreConfig(KeyStoreConfig other) {
		super();
		this.type = other.type;
		this.password = other.password;
		this.keySotoreFile = other.keySotoreFile;
		this.provider = other.provider;
		this.buffer = other.buffer;
	}

	/** {@return the key store file} */
	public File getKeyStoreFile() {
		return keySotoreFile.toFile();
	}

	/**
	 * Get the key store as a buffer
	 *
	 * @return the buffer
	 */
	public Buffer getBuffer() {
		return buffer;
	}

	/**
	 * Set the key store from buffer
	 *
	 * @param buffer new buffer
	 * @return for fluently coding
	 */
	public KeyStoreConfig setBuffer(Buffer buffer) {
		this.buffer = buffer;
		return this;
	}

	/**
	 * Get the {@link KeyStoreHelper}
	 *
	 * @return the helper result
	 */
	public KeyStoreHelper helper() {
		try {
			if (this.helper == null) {
				this.helper = new KeyStoreHelper(this);
			}
			return this.helper;
		} catch (Exception e) {
			e.printStackTrace();
			return null;
		}
	}

	/**
	 * Set the key store from file
	 * <p>
	 * The {@link KeyStoreConfig#buffer} automatically allocate buff from file
	 *
	 * @param keySotoreFile new key sotore file
	 * @return for fluently coding
	 */
	public KeyStoreConfig setKeySotoreFile(Path keySotoreFile) {
		try {
			this.keySotoreFile = keySotoreFile;
			try (FileInputStream input = new FileInputStream(getKeyStoreFile())) {
				setBuffer(Buffer.buffer(input));
			}
		} catch (Exception e) {
			e.printStackTrace();
		}
		return this;

	}

	/**
	 * Set the key store type
	 * 
	 * @return for fluently coding
	 */
	public String getType() {
		return type;
	}

	/**
	 * Sets the type.
	 *
	 * @param type new type
	 * @return this key store configuration
	 */
	public KeyStoreConfig setType(String type) {
		this.type = type;
		return this;
	}

	/** {@return the password} */
	public char[] getPassword() {
		return password.toCharArray();
	}

	/**
	 * Set the password for the key store
	 * <p>
	 * if the key store is not encrypted by a password, can be null
	 *
	 * @param password new password
	 * @return this key store configuration
	 */
	public KeyStoreConfig setPassword(String password) {
		this.password = password;
		return this;
	}

	/** {@return the provider} */
	public SslProvider getProvider() {
		return provider;
	}

	/**
	 * Set the {@link SslProvider}
	 * <p>
	 * Default : {@link SslProvider#JDK}
	 *
	 * @param provider new provider
	 * @return this key store configuration
	 */
	public KeyStoreConfig setProvider(SslProvider provider) {
		this.provider = provider;
		return this;
	}

	/** {@return the resulting key store configuration} */
	public abstract KeyStoreConfig copy();

}
