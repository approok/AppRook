package com.approok.core.tls;

import com.approok.core.buffer.Buffer;
import io.netty.handler.ssl.SslProvider;

import java.nio.file.Path;

/** Settings for a PKCS12 key store used for TLS. */
public class PfxConfig extends KeyStoreConfig {

	private static final long serialVersionUID = 1L;

	/** Creates a pfx configuration with its default settings. */
	public PfxConfig() {
		super();
		setType("PKCS12");
	}
	
	/**
	 * Creates a pfx configuration from the supplied instance.
	 *
	 * @param other source instance
	 */
	protected PfxConfig(KeyStoreConfig other) {
		super(other);
		setType("PKCS12");
	}

	@Override
	public KeyStoreConfig copy() {
		return new JksConfig(this);
	}
	
	@Override
	public PfxConfig setKeySotoreFile(Path keySotoreFile) {
		return (PfxConfig) super.setKeySotoreFile(keySotoreFile);
	}

	@Override
	public PfxConfig setBuffer(Buffer buffer) {
		return (PfxConfig) super.setBuffer(buffer);
	}

	@Override
	public PfxConfig setPassword(String password) {
		return (PfxConfig) super.setPassword(password);
	}

	@Override
	public PfxConfig setProvider(SslProvider provider) {
		return (PfxConfig) super.setProvider(provider);
	}

	@Override
	public PfxConfig setType(String type) {
		return (PfxConfig) super.setType(type);
	}

}
