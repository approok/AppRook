package com.approok.core.tls;

import io.netty.handler.ssl.OpenSsl;
import io.netty.handler.ssl.SslProvider;

import javax.net.ssl.SSLEngine;

/** Base settings used to configure a TLS engine. */
public abstract class SSLEngineConfig {

	/** Creates a TLS engine configuration with its default settings. */
	public SSLEngineConfig() {
	}

	/** {@return whether this TLS engine configuration is available} */
	public abstract boolean isAvailable();

	/** {@return whether alpn available is set} */
	public abstract boolean isAlpnAvailable();

	/** {@return whether session cache enabled is set} */
	public abstract boolean isSessionCacheEnabled();

	/** Configuration for TLS engines provided by the JDK. */
	public static class JDKSslEngineConfig extends SSLEngineConfig {

		/** Creates a TLS engine configuration with its default settings. */
		public JDKSslEngineConfig() {
		}

		@Override
		public boolean isAvailable() {
			return true;

		}

		@Override
		public boolean isAlpnAvailable() {
			boolean available = false;
			try {
				// Public method on SSLEngine
				SSLEngine.class.getDeclaredMethod("getApplicationProtocol");
				available = true;
			} catch (Exception e) {
				e.printStackTrace();
			}
			return available;
		}

		@Override
		public boolean isSessionCacheEnabled() {
			return false;
		}

	}

	/** Configuration for TLS engines backed by OpenSSL. */
	public static class OpenSSLEngineConfig extends SSLEngineConfig {

		/** Creates a TLS engine configuration with its default settings. */
		public OpenSSLEngineConfig() {
		}
		/** Default session cache enabled. */
		public static final boolean DEFAULT_SESSION_CACHE_ENABLED = true;
		private boolean sessionCacheEnabled;

		@Override
		public boolean isAvailable() {
			return OpenSsl.isAvailable();

		}

		@Override
		public boolean isAlpnAvailable() {
			return SslProvider.isAlpnSupported(SslProvider.OPENSSL);
		}

		/**
		 * Set the session Cache Enabled in OpenSsl session server context
		 *
		 * @param sessionCacheEnabled true if session cache is enabled
		 * @return for fluently coding
		 */
		public OpenSSLEngineConfig setSessionCacheEnabled(boolean sessionCacheEnabled) {
			this.sessionCacheEnabled = sessionCacheEnabled;
			return this;
		}

		@Override
		public boolean isSessionCacheEnabled() {
			return this.sessionCacheEnabled;
		}

	}

	/** Openssl engine configuration. */
	public static OpenSSLEngineConfig OPENSSL_ENGINE_CONFIG = new OpenSSLEngineConfig();
	/** Jdk TLS engine configuration. */
	public static JDKSslEngineConfig JDK_SSL_ENGINE_CONFIG = new JDKSslEngineConfig();

}
