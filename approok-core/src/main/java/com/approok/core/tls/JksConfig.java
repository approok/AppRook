package com.approok.core.tls;

import com.approok.core.buffer.Buffer;
import io.netty.handler.ssl.SslProvider;

import java.nio.file.Path;

/** Settings for a Java KeyStore used for TLS. */
public class JksConfig extends KeyStoreConfig {

	private static final long serialVersionUID = 5312300029837541499L;

	/** Creates a JKS configuration with its default settings. */
	public JksConfig() {
		super();
		setType("JKS");
	}

	/**
	 * Creates a JKS configuration from the supplied instance.
	 *
	 * @param other source instance
	 */
	protected JksConfig(KeyStoreConfig other) {
		super(other);
		setType("JKS");
	}

	@Override
	public KeyStoreConfig copy() {
		return new JksConfig(this);
	}

	@Override
	public JksConfig setKeySotoreFile(Path keySotoreFile) {
		return (JksConfig) super.setKeySotoreFile(keySotoreFile);
	}

	@Override
	public JksConfig setBuffer(Buffer buffer) {
		return (JksConfig) super.setBuffer(buffer);
	}

	@Override
	public JksConfig setPassword(String password) {
		return (JksConfig) super.setPassword(password);
	}

	@Override
	public JksConfig setProvider(SslProvider provider) {
		return (JksConfig) super.setProvider(provider);
	}

	@Override
	public JksConfig setType(String type) {
		return (JksConfig) super.setType(type);
	}

}
