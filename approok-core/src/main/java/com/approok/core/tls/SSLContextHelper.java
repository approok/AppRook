package com.approok.core.tls;

import com.approok.core.socket.tcp.AbstractTCPServerConfig;
import io.netty.handler.ssl.*;
import io.netty.handler.ssl.util.InsecureTrustManagerFactory;

import javax.net.ssl.*;
import java.io.FileInputStream;
import java.io.InputStream;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Arrays;

/**
 * Builds Netty TLS contexts from network settings or a Java SSL context from key-store
 * inputs. Server and client construction report failure differently. The configured trust
 * store supplies client trust managers and client key material is optional.
 */
public class SSLContextHelper {

	/** Creates a helper for constructing TLS contexts. */
	public SSLContextHelper() {
	}

	/** Key store configuration. */
	protected KeyStoreConfig mKeyStoreConfig;
	private SSLNetworkConfig mSslNetworkConfig;

	/**
	 * Binds the helper to the supplied configuration and its current key-store reference.
	 * @param sslNetworkConfig TLS settings for the connection
	 * @return an initialized helper, or null if initialization fails
	 */
	public static SSLContextHelper create(SSLNetworkConfig sslNetworkConfig) {

		try {

			SSLContextHelper contextHelper = new SSLContextHelper();
			contextHelper.mKeyStoreConfig = sslNetworkConfig.getKeyStoreConfig();
			contextHelper.mSslNetworkConfig = sslNetworkConfig;
			return contextHelper;
		} catch (Exception e) {
			e.printStackTrace();
			return null;
		}

	}

	/**
	 * Builds a server context from a TCP server configuration, including its configured
	 * client-authentication mode.
	 * @return a Netty server TLS context, or null after logging a construction failure
	 */
	public SslContext forServer() {
		return forServer(false);
	}

	/**
	 * Builds a server TLS context. Cluster peer authentication uses the explicit trust store.
	 *
	 * @param requirePeerAuthentication whether to use the explicit store and fail on setup errors
	 * @return the server TLS context
	 */
	public SslContext forServer(boolean requirePeerAuthentication) {
		try {
			KeyStoreConfig trust = requirePeerAuthentication ? mSslNetworkConfig.getTrustStoreConfig() : mKeyStoreConfig;
			SslContextBuilder builder = SslContextBuilder.forServer(mKeyStoreConfig.helper().getKeyManagerFactory())
					.trustManager(trust.helper().getTrustManagerFactory())
					.protocols(mSslNetworkConfig.getEnabledSecureTransportProtocols())
					.keyStoreType(mKeyStoreConfig.getType())
					.clientAuth(((AbstractTCPServerConfig) mSslNetworkConfig).getClientAuth())
					.sslProvider(mKeyStoreConfig.getProvider());
			initBuilder(builder,null,-1);
			return builder.build();
		} catch (Exception e) {
			if (requirePeerAuthentication) throw new IllegalStateException("Cannot initialize cluster server TLS context", e);
			e.printStackTrace();
			return null;
		}

	}
	/**
	 * Builds a client context without supplying an explicit peer to the builder.
	 * @return a Netty client TLS context
	 * @throws IllegalStateException if the context cannot be built
	 */
	public SslContext forClient() {
		return forClient(null,-1);
	}
	/**
	 * Builds a client context from protocols, trust settings and optional client keys.
	 * @param host peer hostname, or null if unavailable
	 * @param port peer port, or minus one when unavailable
	 * @return a Netty client TLS context
	 * @throws IllegalStateException if the context cannot be built
	 */
	public SslContext forClient(String host, int port) {
		try {

			SslContextBuilder builder = SslContextBuilder.forClient()
					.protocols(mSslNetworkConfig.getEnabledSecureTransportProtocols());
			// A client needs a trust store; a private key is optional (mutual TLS only).
			KeyStoreConfig trust = mSslNetworkConfig.getTrustStoreConfig();
			if (trust != null) builder.trustManager(trust.helper().getTrustManagerFactory());
			else if (mKeyStoreConfig != null) builder.trustManager(mKeyStoreConfig.helper().getTrustManagerFactory());
			if (mKeyStoreConfig != null) builder.keyManager(mKeyStoreConfig.helper().getKeyManagerFactory());
			initBuilder(builder,host,port);
			return builder.build();

		} catch (Exception e) {
			throw new IllegalStateException("Cannot initialize client TLS context", e);
		}
	}

	/** {@return the for client trust all result} */
	public static SslContext forClientTrustAll() {
		try {

			SslContextBuilder builder = SslContextBuilder.forClient().clientAuth(ClientAuth.NONE)
					.trustManager(InsecureTrustManagerFactory.INSTANCE);

			return builder.build();

		} catch (Exception e) {
			e.printStackTrace();
			return null;
		}
	}

	private void initBuilder(SslContextBuilder builder,String host, int port) {
		try {
			if (mKeyStoreConfig != null && mKeyStoreConfig.getProvider() == SslProvider.OPENSSL) {
				builder.ciphers(OpenSsl.availableOpenSslCipherSuites());
			} else {
				builder.sslProvider(SslProvider.JDK);
				SSLContext context = SSLContext.getInstance("TLS");
				KeyStoreConfig trust = mSslNetworkConfig.getTrustStoreConfig() != null
						? mSslNetworkConfig.getTrustStoreConfig() : mKeyStoreConfig;
				context.init(mKeyStoreConfig == null ? null : mKeyStoreConfig.helper().getKeyManagerFactory().getKeyManagers(),
						trust == null ? null : trust.helper().getTrustManagerFactory().getTrustManagers(),
						new SecureRandom());
				SSLEngine engine;
				if (host!= null) {
					 engine = context.createSSLEngine(host,port);
					// host/port ile oluşturulduğunda bu engine client tarafı içindir
					engine.setUseClientMode(true);
				}else {
					 engine = context.createSSLEngine();
					// host/port yoksa cipher suite keşfi için server mode kullanabilir
					engine.setUseClientMode(false);
				}
				builder.ciphers(Arrays.asList(engine.getEnabledCipherSuites()));

			}
			if (mSslNetworkConfig.isUseAlpn()) {
				builder.applicationProtocolConfig(new ApplicationProtocolConfig(ApplicationProtocolConfig.Protocol.ALPN,
						ApplicationProtocolConfig.SelectorFailureBehavior.NO_ADVERTISE,
						ApplicationProtocolConfig.SelectedListenerFailureBehavior.ACCEPT,
						mSslNetworkConfig.getApplicationProtocols()));
			}

			SslContext sslContext = builder.build();

			if (sslContext instanceof OpenSslServerContext) {
				SSLSessionContext sslSessionContext = sslContext.sessionContext();
				if (sslSessionContext instanceof OpenSslServerSessionContext) {
					((OpenSslServerSessionContext) sslSessionContext)
							.setSessionCacheEnabled(mSslNetworkConfig.getSslEngineConfig().isSessionCacheEnabled());
				}
			}
		} catch (Exception e) {
			e.printStackTrace();
		}

	}

	/**
	 * Generates a {@link SSLContext} object and initializes it with the data read
	 * from the given {@link InputStream}.
	 *
	 * <p>
	 * In order to take advantage of the specialized certificate format supported by
	 * this certificate factory, the returned certificate object can be typecast to
	 * the corresponding certificate class. For example, if this certificate factory
	 * implements X.509 certificates, the returned certificate object can be
	 * typecast to the {@code X509Certificate} class.
	 *
	 * <p>
	 * In the case of a certificate factory for X.509 certificates, the certificate
	 * provided in {@code inStream} must be DER-encoded and may be supplied in
	 * binary or printable (Base64) encoding. If the certificate is provided in
	 * Base64 encoding, it must be bounded at the beginning by -----BEGIN
	 * CERTIFICATE-----, and must be bounded at the end by -----END
	 * CERTIFICATE-----.
	 *
	 *
	 *
	 * @param stream stream for this operation
	 * @param certificateType the name of the requested certificate type.See the
	 *                        CertificateFactory section in the Java Security
	 *                        Standard Algorithm Names Specificationfor information
	 *                        about standard certificate types. In case type is null
	 *                        {@code X.509} used
	 * @param algorithm       the standard name of the requested trust management
	 *                        algorithm. See the TrustManagerFactory section in the
	 *                        Java Security StandardAlgorithm Names Specification
	 *                        for information about standardalgorithm names.
	 *                        <p>
	 *                        In case algorithm is null
	 *                        {@link TrustManagerFactory#getDefaultAlgorithm()} used
	 * @param protocol        protocol the standard name of the requested protocol.
	 *                        See the SSLContext section in the <a href=
	 *                        "{@docRoot}/../specs/security/standard-names.html#sslcontext-algorithms"> Java
	 *                        Security Standard Algorithm Names Specification</a>
	 *                        for information about standard protocol names.
	 * @return {@link SSLContext}
	 * @throws Exception the requested resource cannot be initialized
	 */
	public static SSLContext createSSLContext(InputStream stream, String certificateType, String algorithm,
			String protocol) throws Exception {

		CertificateFactory fact = CertificateFactory.getInstance(certificateType == null ? "X.509" : certificateType);
		X509Certificate cer = (X509Certificate) fact.generateCertificate(stream);
		TrustManagerFactory tmf = TrustManagerFactory
				.getInstance(algorithm == null ? TrustManagerFactory.getDefaultAlgorithm() : algorithm);
		KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
		ks.load(null);
		ks.setCertificateEntry("caCert", cer);
		tmf.init(ks);

		SSLContext sslContext = SSLContext.getInstance(protocol == null ? "TLS" : protocol);
		sslContext.init(null, tmf.getTrustManagers(), null);
		return sslContext;

	}

	/**
	 * * Generates a {@link SSLContext} object and initializes it with the data read
	 * from the given {@link KeyStoreConfig}.
	 *
	 * <p>
	 * In order to take advantage of the specialized certificate format supported by
	 * this certificate factory, the returned certificate object can be typecast to
	 * the corresponding certificate class. For example, if this certificate factory
	 * implements X.509 certificates, the returned certificate object can be
	 * typecast to the {@code X509Certificate} class.
	 *
	 * <p>
	 * In the case of a certificate factory for X.509 certificates, the certificate
	 * provided in {@code inStream} must be DER-encoded and may be supplied in
	 * binary or printable (Base64) encoding. If the certificate is provided in
	 * Base64 encoding, it must be bounded at the beginning by -----BEGIN
	 * CERTIFICATE-----, and must be bounded at the end by -----END
	 * CERTIFICATE-----.
	 *
	 *
	 *
	 * @param sslKeyStoreConfig TLS key store configuration for this operation
	 * @param algorithm         the standard name of the requested trust management
	 *                          algorithm. See the TrustManagerFactory section in
	 *                          the Java Security StandardAlgorithm Names
	 *                          Specification for information about
	 *                          standardalgorithm names.
	 *                          <p>
	 *                          In case algorithm is null
	 *                          {@link TrustManagerFactory#getDefaultAlgorithm()}
	 *                          used
	 * @param protocol          protocol the standard name of the requested
	 *                          protocol. See the SSLContext section in the <a href=
	 *                          "{@docRoot}/../specs/security/standard-names.html#sslcontext-algorithms"> Java
	 *                          Security Standard Algorithm Names Specification</a>
	 *                          for information about standard protocol names.
	 * @return {@link SSLContext}
	 * @throws Exception the requested resource cannot be initialized
	 */
	public static SSLContext createSSLContext(KeyStoreConfig sslKeyStoreConfig, String algorithm, String protocol)
			throws Exception {

		KeyStore keystore = KeyStore.getInstance(sslKeyStoreConfig.getType());

		FileInputStream fileInputStream = new FileInputStream(sslKeyStoreConfig.getKeyStoreFile());

		keystore.load(fileInputStream, sslKeyStoreConfig.getPassword());

		KeyManagerFactory keyManagerFactory = KeyManagerFactory
				.getInstance(algorithm == null ? TrustManagerFactory.getDefaultAlgorithm() : algorithm);
		keyManagerFactory.init(keystore, sslKeyStoreConfig.getPassword());

		SSLContext context = SSLContext.getInstance(protocol == null ? "TLS" : protocol);
		TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
		factory.init(keystore);
		context.init(keyManagerFactory.getKeyManagers(), factory.getTrustManagers(), new SecureRandom());
		return context;

	}

}
