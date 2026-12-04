package com.approok.provider.mysql;

import java.io.Serializable;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import com.approok.provider.core.sql.SQLConnectionOptions;

/**
 * Mutable settings for a MySQL connection. Set host, port and database and
 * credentials before the pool opens any connections.
 * @author Muharrem Uğurelli
 */

public class MySQLConnectionOptions extends SQLConnectionOptions {

	private static final long serialVersionUID = 2455821476151539169L;
	/** Default charset. */
	public static final String DEFAULT_CHARSET = "utf8mb4";
	/** Default use affected rows. */
	public static final boolean DEFAULT_USE_AFFECTED_ROWS = false;
	/** Default time zone. */
	public static final String DEFAULT_TIME_ZONE = "UTC";
	/** Default character encoding. */
	public static final String DEFAULT_CHARACTER_ENCODING = "UTF-8";

	private static final String SSL_MODE = "sslMode";
	private static final String USE_SSL = "useSSL";
	private static final String REQUIRE_SSL = "requireSSL";
	private static final String VERIFY_SERVER_CERTIFICATE = "verifyServerCertificate";
	private static final String CLIENT_KEY_STORE_URL = "clientCertificateKeyStoreUrl";
	private static final String CLIENT_KEY_STORE_TYPE = "clientCertificateKeyStoreType";
	private static final String CLIENT_KEY_STORE_PASSWORD = "clientCertificateKeyStorePassword";
	private static final String TRUST_KEY_STORE_URL = "trustCertificateKeyStoreUrl";
	private static final String TRUST_KEY_STORE_TYPE = "trustCertificateKeyStoreType";
	private static final String TRUST_KEY_STORE_PASSWORD = "trustCertificateKeyStorePassword";
	private static final String DEFAULT_KEY_STORE_TYPE = "JKS";

	/** Client certificate key store URL. */
	private String clientCertificateKeyStoreUrl = "";
	/** Client certificate key store type. */
	private String clientCertificateKeyStoreType = DEFAULT_KEY_STORE_TYPE;
	/** Client certificate key store password. */
	private String clientCertificateKeyStorePassword = "";
	/** Trust certificate key store URL. */
	private String trustCertificateKeyStoreUrl = "";
	/** Trust certificate key store type. */
	private String trustCertificateKeyStoreType = DEFAULT_KEY_STORE_TYPE;
	/** Trust certificate key store password. */
	private String trustCertificateKeyStorePassword = "";
	/** TLS mode. */
	private SslMode sslMode = SslMode.DISABLED;
	/** Use TLS. */
	private boolean useSSL = false;
	/** Require TLS. */
	private boolean requireSSL = false;
	/** Verify server certificate. */
	private boolean verifyServerCertificate = false;
	/** Explicit TLS options. */
	private Set<String> explicitSslOptions;
	/** TLS property overrides. */
	private Map<String, SslPropertyOverride> sslPropertyOverrides;
	/** Connect time out. */
	private long connectTimeOut = 0;
	/** Socket timeout in milliseconds. */
	private long socketTimeout = 0;

	/** Creates MySQL connection settings with the adapter defaults. */
	public MySQLConnectionOptions() {
		super();
	}

	/**
	 * Builds the JDBC URL from the server and database settings and assembles Connector/J
	 * properties.
	 */
	@Override
	public void buildURL() {
		Properties properties = getConfigurationProperties();
		if (getUser() != null) {
			properties.setProperty("user", getUser());
		}
		if (getPassword() != null) {
			properties.setProperty("password", getPassword());
		}

		applySslProperties(properties);

		if (getConnectTimeOut() != 0) {
			properties.setProperty("connectTimeout", String.valueOf(getConnectTimeOut()));
		}
		if (getSocketTimeout() != 0) {
			properties.setProperty("socketTimeout", String.valueOf(getSocketTimeout()));
		}

		setConnectionURL("jdbc:mysql://" + getHost() + ":" + getPort() + "/" + getDatabase());
	}

	private void applySslProperties(Properties properties) {
		restoreSslProperties(properties);

		SslMode mode = getSslMode();
		if (mode != null && isSslOptionSet(SSL_MODE, mode != SslMode.DISABLED)) {
			overrideSslProperty(properties, SSL_MODE, mode.name());
		}

		String configuredMode = properties.getProperty(SSL_MODE);
		if (configuredMode == null) {
			applyLegacySslOption(properties, USE_SSL, isUseSSL());
			applyLegacySslOption(properties, REQUIRE_SSL, isRequireSSL());
			applyLegacySslOption(properties, VERIFY_SERVER_CERTIFICATE, isVerifyServerCertificate());
		}

		String legacyUseSsl = properties.getProperty(USE_SSL);
		boolean sslDisabled = configuredMode != null
				? SslMode.DISABLED.name().equalsIgnoreCase(configuredMode)
				: "false".equalsIgnoreCase(legacyUseSsl) || "no".equalsIgnoreCase(legacyUseSsl);
		if (sslDisabled) {
			return;
		}

		applyKeyStoreOption(properties, CLIENT_KEY_STORE_URL, getClientCertificateKeyStoreUrl(), "");
		applyKeyStoreOption(properties, CLIENT_KEY_STORE_TYPE, getClientCertificateKeyStoreType(), DEFAULT_KEY_STORE_TYPE);
		applyKeyStoreOption(properties, CLIENT_KEY_STORE_PASSWORD, getClientCertificateKeyStorePassword(), "");
		applyKeyStoreOption(properties, TRUST_KEY_STORE_URL, getTrustCertificateKeyStoreUrl(), "");
		applyKeyStoreOption(properties, TRUST_KEY_STORE_TYPE, getTrustCertificateKeyStoreType(), DEFAULT_KEY_STORE_TYPE);
		applyKeyStoreOption(properties, TRUST_KEY_STORE_PASSWORD, getTrustCertificateKeyStorePassword(), "");
	}

	private void applyLegacySslOption(Properties properties, String key, boolean value) {
		if (isSslOptionSet(key, value)) {
			overrideSslProperty(properties, key, Boolean.toString(value));
		}
	}

	private void applyKeyStoreOption(Properties properties, String key, String value, String defaultValue) {
		if (value != null && isSslOptionSet(key, !defaultValue.equals(value))) {
			overrideSslProperty(properties, key, value);
		}
	}

	private boolean isSslOptionSet(String key, boolean differsFromDefault) {
		// Older serialized options only stored the field values.
		return differsFromDefault || (explicitSslOptions != null && explicitSslOptions.contains(key));
	}

	private void markSslOptionSet(String key) {
		if (explicitSslOptions == null) {
			explicitSslOptions = new HashSet<>();
		}
		explicitSslOptions.add(key);
	}

	private void overrideSslProperty(Properties properties, String key, String value) {
		Object originalValue = properties.setProperty(key, value);
		if (value.equals(originalValue)) {
			return;
		}
		if (sslPropertyOverrides == null) {
			sslPropertyOverrides = new HashMap<>();
		}
		sslPropertyOverrides.put(key, new SslPropertyOverride(originalValue, value));
	}

	private void restoreSslProperties(Properties properties) {
		if (sslPropertyOverrides == null) {
			return;
		}
		sslPropertyOverrides.forEach((key, override) -> {
			// Preserve any caller edits made through the shared Properties object.
			if (override.generatedValue().equals(properties.get(key))) {
				if (override.originalValue() == null) {
					properties.remove(key);
				} else {
					properties.put(key, override.originalValue());
				}
			}
		});
		sslPropertyOverrides = null;
	}

	/**
	 * Records one TLS override so applying new TLS settings can restore the earlier property.
	 *
	 * @param originalValue property value before applying TLS settings, or {@code null} if absent
	 * @param generatedValue value written by the TLS settings
	 */
	private record SslPropertyOverride(Object originalValue, String generatedValue) implements Serializable {
	}

	/**
	 * Replaces the driver properties. Before replacing a different property object, restores any
	 * of its TLS-generated values that still match the generated overrides.
	 *
	 * @param configurationProperties property object to use for future connections
	 */
	@Override
	public void setConfigurationProperties(Properties configurationProperties) {
		Properties previousProperties = super.getConfigurationProperties();
		if (previousProperties != configurationProperties) {
			restoreSslProperties(previousProperties);
		}
		super.setConfigurationProperties(configurationProperties);
	}

	/** {@return the currently configured driver properties} */
	@Override
	public Properties getConfigurationProperties() {
		if (super.getConfigurationProperties() == null) {
			Properties defaultProperties = new Properties();
			defaultProperties.setProperty("serverTimezone", DEFAULT_TIME_ZONE);
			defaultProperties.setProperty("connectionCollation", DEFAULT_CHARACTER_ENCODING);
			defaultProperties.setProperty("charset", DEFAULT_CHARSET);
			super.setConfigurationProperties(defaultProperties);
		}
		return super.getConfigurationProperties();
	}

	@Override
	public String getHost() {
		return super.getHost();
	}

	@Override
	public MySQLConnectionOptions setHost(String host) {
		return (MySQLConnectionOptions) super.setHost(host);
	}

	@Override
	public int getPort() {
		return super.getPort();
	}

	@Override
	public MySQLConnectionOptions setPort(int port) {
		return (MySQLConnectionOptions) super.setPort(port);
	}

	@Override
	public String getUser() {
		return super.getUser();
	}

	@Override
	public MySQLConnectionOptions setUser(String user) {
		return (MySQLConnectionOptions) super.setUser(user);
	}



	@Override
	public MySQLConnectionOptions setPassword(String password) {
		return (MySQLConnectionOptions) super.setPassword(password);
	}

	@Override
	public String getDatabase() {

		return super.getDatabase();
	}

	@Override
	public MySQLConnectionOptions setDatabase(String database) {
		return (MySQLConnectionOptions) super.setDatabase(database);
	}

	/**
	 * Get ClientCertificateKeyStoreUrl Note: URL to the trusted root certificate
	 * KeyStore (if not specified, use defaults) Since version: 5.1.0 More Detail :
	 * <a href=
	 * "https://dev.mysql.com/doc/connector-j/8.0/en/connector-j-reference-configuration-properties.html">MySQL
	 * Configuration Properties </a>
	 *
	 * @return the client certificate key store URL
	 */
	public String getClientCertificateKeyStoreUrl() {
		return clientCertificateKeyStoreUrl;
	}

	/**
	 * Set ClientCertificateKeyStoreUrl Note: URL to the trusted root certificate
	 * KeyStore (if not specified, use defaults) Since version: 5.1.0 More Detail :
	 * <a href=
	 * "https://dev.mysql.com/doc/connector-j/8.0/en/connector-j-reference-configuration-properties.html">MySQL
	 * Configuration Properties </a>
	 *
	 * @param clientCertificateKeyStoreUrl new client certificate key store URL
	 * @return this my SQL connection options
	 */
	public MySQLConnectionOptions setClientCertificateKeyStoreUrl(String clientCertificateKeyStoreUrl) {
		this.clientCertificateKeyStoreUrl = clientCertificateKeyStoreUrl;
		markSslOptionSet(CLIENT_KEY_STORE_URL);
		return this;
	}

	/**
	 * Get ClientCertificateKeyStoreType Note: KeyStore type for client certificates
	 * (NULL or empty means use the default, which is "JKS". Standard keystore types
	 * supported by the JVM are "JKS" and "PKCS12", your environment may have more
	 * available depending on what security products are installed and available to
	 * the JVM. Default: JKS Since version: 5.1.0 More Detail : <a href=
	 * "https://dev.mysql.com/doc/connector-j/8.0/en/connector-j-reference-configuration-properties.html">MySQL
	 * Configuration Properties </a>
	 *
	 * @return the client certificate key store type
	 */

	public String getClientCertificateKeyStoreType() {
		return clientCertificateKeyStoreType;
	}

	/**
	 * Set ClientCertificateKeyStoreType Note: KeyStore type for client certificates
	 * (NULL or empty means use the default, which is "JKS". Standard keystore types
	 * supported by the JVM are "JKS" and "PKCS12", your environment may have more
	 * available depending on what security products are installed and available to
	 * the JVM. Default: JKS Since version: 5.1.0 More Detail : <a href=
	 * "https://dev.mysql.com/doc/connector-j/8.0/en/connector-j-reference-configuration-properties.html">MySQL
	 * Configuration Properties </a>
	 *
	 * @param clientCertificateKeyStoreType new client certificate key store type
	 * @return this my SQL connection options
	 */
	public MySQLConnectionOptions setClientCertificateKeyStoreType(String clientCertificateKeyStoreType) {
		this.clientCertificateKeyStoreType = clientCertificateKeyStoreType;
		markSslOptionSet(CLIENT_KEY_STORE_TYPE);
		return this;
	}

	/**
	 * Get ClientCertificateKeyStorePassword Note: Password for the client
	 * certificates KeyStore Since version: 5.1.0 More Detail : <a href=
	 * "https://dev.mysql.com/doc/connector-j/8.0/en/connector-j-reference-configuration-properties.html">MySQL
	 * Configuration Properties </a>
	 *
	 * @return the client certificate key store password
	 */
	public String getClientCertificateKeyStorePassword() {
		return clientCertificateKeyStorePassword;
	}

	/**
	 * Set ClientCertificateKeyStorePassword Note: Password for the client
	 * certificates KeyStore Since version: 5.1.0 More Detail : <a href=
	 * "https://dev.mysql.com/doc/connector-j/8.0/en/connector-j-reference-configuration-properties.html">MySQL
	 * Configuration Properties </a>
	 *
	 * @param clientCertificateKeyStorePassword new client certificate key store password
	 * @return this my SQL connection options
	 */
	public MySQLConnectionOptions setClientCertificateKeyStorePassword(String clientCertificateKeyStorePassword) {
		this.clientCertificateKeyStorePassword = clientCertificateKeyStorePassword;
		markSslOptionSet(CLIENT_KEY_STORE_PASSWORD);
		return this;
	}

	/**
	 * Get TrustCertificateKeyStoreUrl Note: URL to the trusted root certificate
	 * KeyStore (if not specified, use defaults) Detail : <a href=
	 * "https://dev.mysql.com/doc/connector-j/8.0/en/connector-j-reference-configuration-properties.html">MySQL
	 * Configuration Properties </a>
	 *
	 * @return the trust certificate key store URL
	 */
	public String getTrustCertificateKeyStoreUrl() {
		return trustCertificateKeyStoreUrl;
	}

	/**
	 * Set TrustCertificateKeyStoreUrl Note: URL to the trusted root certificate
	 * KeyStore (if not specified, use defaults) Detail : <a href=
	 * "https://dev.mysql.com/doc/connector-j/8.0/en/connector-j-reference-configuration-properties.html">MySQL
	 * Configuration Properties </a>
	 *
	 * @param trustCertificateKeyStoreUrl new trust certificate key store URL
	 * @return this my SQL connection options
	 */
	public MySQLConnectionOptions setTrustCertificateKeyStoreUrl(String trustCertificateKeyStoreUrl) {
		this.trustCertificateKeyStoreUrl = trustCertificateKeyStoreUrl;
		markSslOptionSet(TRUST_KEY_STORE_URL);
		return this;
	}

	/**
	 * Get TrustCertificateKeyStoreType Note: KeyStore type for trusted root
	 * certificates (NULL or empty means use the default, which is "JKS". Standard
	 * keystore types supported by the JVM are "JKS" and "PKCS12", your environment
	 * may have more available depending on what security products are installed and
	 * available to the JVM. Detail : <a href=
	 * "https://dev.mysql.com/doc/connector-j/8.0/en/connector-j-reference-configuration-properties.html">MySQL
	 * Configuration Properties </a>
	 *
	 * @return the trust certificate key store type
	 */
	public String getTrustCertificateKeyStoreType() {
		return trustCertificateKeyStoreType;
	}

	/**
	 * Set TrustCertificateKeyStoreType Note: KeyStore type for trusted root
	 * certificates (NULL or empty means use the default, which is "JKS". Standard
	 * keystore types supported by the JVM are "JKS" and "PKCS12", your environment
	 * may have more available depending on what security products are installed and
	 * available to the JVM. Detail : <a href=
	 * "https://dev.mysql.com/doc/connector-j/8.0/en/connector-j-reference-configuration-properties.html">MySQL
	 * Configuration Properties </a>
	 *
	 * @param trustCertificateKeyStoreType new trust certificate key store type
	 * @return this my SQL connection options
	 */
	public MySQLConnectionOptions setTrustCertificateKeyStoreType(String trustCertificateKeyStoreType) {
		this.trustCertificateKeyStoreType = trustCertificateKeyStoreType;
		markSslOptionSet(TRUST_KEY_STORE_TYPE);
		return this;
	}

	/**
	 * Get TrustCertificateKeyStorePassword Note: Password for the trusted root
	 * certificates KeyStore Detail : <a href=
	 * "https://dev.mysql.com/doc/connector-j/8.0/en/connector-j-reference-configuration-properties.html">MySQL
	 * Configuration Properties </a>
	 *
	 * @return the trust certificate key store password
	 */
	public String getTrustCertificateKeyStorePassword() {
		return trustCertificateKeyStorePassword;
	}

	/**
	 * Set TrustCertificateKeyStorePassword Note: Password for the trusted root
	 * certificates KeyStore Detail : <a href=
	 * "https://dev.mysql.com/doc/connector-j/8.0/en/connector-j-reference-configuration-properties.html">MySQL
	 * Configuration Properties </a>
	 *
	 * @param trustCertificateKeyStorePassword new trust certificate key store password
	 * @return this my SQL connection options
	 */
	public MySQLConnectionOptions setTrustCertificateKeyStorePassword(String trustCertificateKeyStorePassword) {
		this.trustCertificateKeyStorePassword = trustCertificateKeyStorePassword;
		markSslOptionSet(TRUST_KEY_STORE_PASSWORD);
		return this;
	}

	/**
	 * Get SslMode Note: By default, network connections are SSL encrypted; this
	 * property permits secure connections to be turned off, or a different levels
	 * of security to be chosen. The following values are allowed: "DISABLED" -
	 * Establish unencrypted connections; "PREFERRED" - (default) Establish
	 * encrypted connections if the server enabled them, otherwise fall back to
	 * unencrypted connections; "REQUIRED" - Establish secure connections if the
	 * server enabled them, fail otherwise; "VERIFY_CA" - Like "REQUIRED" but
	 * additionally verify the server TLS certificate against the configured
	 * Certificate Authority (CA) certificates; "VERIFY_IDENTITY" - Like
	 * "VERIFY_CA", but additionally verify that the server certificate matches the
	 * host to which the connection is attempted. This property replaced the
	 * deprecated legacy properties "useSSL", "requireSSL", and
	 * "verifyServerCertificate", which are still accepted but translated into a
	 * value for "sslMode" if "sslMode" is not explicitly set: "useSSL=false" is
	 * translated to "sslMode=DISABLED"; {"useSSL=true", "requireSSL=false",
	 * "verifyServerCertificate=false"} is translated to "sslMode=PREFERRED";
	 * {"useSSL=true", "requireSSL=true", "verifyServerCertificate=false"} is
	 * translated to "sslMode=REQUIRED"; {"useSSL=true" AND
	 * "verifyServerCertificate=true"} is translated to "sslMode=VERIFY_CA". There
	 * is no equivalent legacy settings for "sslMode=VERIFY_IDENTITY". Note that,
	 * for ALL server versions, the default setting of "sslMode" is "PREFERRED", and
	 * it is equivalent to the legacy settings of "useSSL=true", "requireSSL=false",
	 * and "verifyServerCertificate=false", which are different from their default
	 * settings for Connector/J 8.0.12 and earlier in some situations. Applications
	 * that continue to use the legacy properties and rely on their old default
	 * settings should be reviewed. The legacy properties are ignored if "sslMode"
	 * is set explicitly. If none of "sslMode" or "useSSL" is set explicitly, the
	 * default setting of "sslMode=PREFERRED" applies. Default: DISABLED Detail :
	 * <a href=
	 * "https://dev.mysql.com/doc/connector-j/8.0/en/connector-j-reference-configuration-properties.html">MySQL
	 * Configuration Properties </a>
	 *
	 * @return the TLS mode
	 */
	public SslMode getSslMode() {
		return sslMode;
	}

	/**
	 * Sets the explicit SSL mode written to the Connector/J properties at URL build time.
	 * @param sslMode explicit mode, or null to use existing properties and legacy flags
	 * @return this configuration
	 */
	public MySQLConnectionOptions setSslMode(SslMode sslMode) {
		this.sslMode = sslMode;
		markSslOptionSet(SSL_MODE);
		return this;
	}

	/**
	 * Get UseSSL Note: For 8.0.12 and earlier: Use SSL when communicating with the
	 * server (true/false), default is 'true' when connecting to MySQL 5.5.45+,
	 * 5.6.26+ or 5.7.6+, otherwise default is 'false'. For 8.0.13 and later:
	 * Default is 'true'. DEPRECATED. See sslMode property description for details.
	 * Default: true <a href=
	 * "https://dev.mysql.com/doc/connector-j/8.0/en/connector-j-reference-configuration-properties.html">MySQL
	 * Configuration Properties </a>
	 *
	 * @return whether use TLS is set
	 */
	public boolean isUseSSL() {
		return useSSL;
	}

	/**
	 * Set UseSSL Note: For 8.0.12 and earlier: Use SSL when communicating with the
	 * server (true/false), default is 'true' when connecting to MySQL 5.5.45+,
	 * 5.6.26+ or 5.7.6+, otherwise default is 'false'. For 8.0.13 and later:
	 * Default is 'true'. DEPRECATED. See sslMode property description for details.
	 * Default: true <a href=
	 * "https://dev.mysql.com/doc/connector-j/8.0/en/connector-j-reference-configuration-properties.html">MySQL
	 * Configuration Properties </a>
	 *
	 * @param useSSL new use TLS
	 * @return this my SQL connection options
	 */
	public MySQLConnectionOptions setUseSSL(boolean useSSL) {
		this.useSSL = useSSL;
		markSslOptionSet(USE_SSL);
		return this;
	}

	/**
	 * Get RequireSSL Note: For 8.0.12 and earlier: Require server support of SSL
	 * connection if useSSL=true? (defaults to 'false'). For 8.0.13 and later:
	 * DEPRECATED. See sslMode property description for details. Default: false
	 * <a href=
	 * "https://dev.mysql.com/doc/connector-j/8.0/en/connector-j-reference-configuration-properties.html">MySQL
	 * Configuration Properties </a>
	 *
	 * @return whether require TLS is set
	 */
	public boolean isRequireSSL() {
		return requireSSL;
	}

	/**
	 * Set RequireSSL Note: For 8.0.12 and earlier: Require server support of SSL
	 * connection if useSSL=true? (defaults to 'false'). For 8.0.13 and later:
	 * DEPRECATED. See sslMode property description for details. Default: false
	 * <a href=
	 * "https://dev.mysql.com/doc/connector-j/8.0/en/connector-j-reference-configuration-properties.html">MySQL
	 * Configuration Properties </a>
	 *
	 * @param requireSSL new require TLS
	 * @return this my SQL connection options
	 */
	public MySQLConnectionOptions setRequireSSL(boolean requireSSL) {
		this.requireSSL = requireSSL;
		markSslOptionSet(REQUIRE_SSL);
		return this;
	}

	/**
	 * Get VerifyServerCertificate Note: For 8.0.12 and earlier: If "useSSL" is set
	 * to "true", should the driver verify the server's certificate? When using this
	 * feature, the keystore parameters should be specified by the
	 * "clientCertificateKeyStore*" properties, rather than system properties.
	 * Default is 'false' when connecting to MySQL 5.5.45+, 5.6.26+ or 5.7.6+ and
	 * "useSSL" was not explicitly set to "true". Otherwise default is 'true'. For
	 * 8.0.13 and later: Default is 'false'. DEPRECATED. See sslMode property
	 * description for details. Default: false <a href=
	 * "https://dev.mysql.com/doc/connector-j/8.0/en/connector-j-reference-configuration-properties.html">MySQL
	 * Configuration Properties </a>
	 *
	 * @return whether verify server certificate is set
	 */
	public boolean isVerifyServerCertificate() {
		return verifyServerCertificate;
	}

	/**
	 * Set VerifyServerCertificate Note: For 8.0.12 and earlier: If "useSSL" is set
	 * to "true", should the driver verify the server's certificate? When using this
	 * feature, the keystore parameters should be specified by the
	 * "clientCertificateKeyStore*" properties, rather than system properties.
	 * Default is 'false' when connecting to MySQL 5.5.45+, 5.6.26+ or 5.7.6+ and
	 * "useSSL" was not explicitly set to "true". Otherwise default is 'true'. For
	 * 8.0.13 and later: Default is 'false'. DEPRECATED. See sslMode property
	 * description for details. Default: false <a href=
	 * "https://dev.mysql.com/doc/connector-j/8.0/en/connector-j-reference-configuration-properties.html">MySQL
	 * Configuration Properties </a>
	 *
	 * @param verifyServerCertificate new verify server certificate
	 * @return this my SQL connection options
	 */
	public MySQLConnectionOptions setVerifyServerCertificate(boolean verifyServerCertificate) {
		this.verifyServerCertificate = verifyServerCertificate;
		markSslOptionSet(VERIFY_SERVER_CERTIFICATE);
		return this;
	}

	/**
	 * Get ConnectionTimeout Timeout for socket connect (in milliseconds), with 0
	 * being no timeout. Only works on JDK-1.4 or newer. Defaults to '0'. Default: 0
	 * Since version: 3.0.1
	 *
	 * @return the connect time out
	 */

	public long getConnectTimeOut() {
		return connectTimeOut;
	}

	/**
	 * Sets the socket connection timeout for Connector/J.
	 * @param connectionTimeout timeout in milliseconds, with zero omitting the option
	 */
	public void setConnectTimeOut(long connectionTimeout) {
		this.connectTimeOut = connectionTimeout;
	}

	/**
	 * Get SocketTimeout Timeout (in milliseconds) on network socket operations (0,
	 * the default means no timeout). Default: 0 Since version: 3.0.1
	 *
	 * @return the socket timeout in milliseconds
	 */
	public long getSocketTimeout() {
		return socketTimeout;
	}

	/**
	 * Sets the network socket operation timeout for Connector/J.
	 * @param socketTimeout timeout in milliseconds, with zero omitting the option
	 */
	public void setSocketTimeout(long socketTimeout) {
		this.socketTimeout = socketTimeout;
	}

}
