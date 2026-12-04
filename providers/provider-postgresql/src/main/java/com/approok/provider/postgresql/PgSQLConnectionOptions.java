package com.approok.provider.postgresql;

import java.util.Properties;

import com.approok.provider.core.sql.SQLConnectionOptions;

/**
 * Mutable settings for a PostgreSQL connection. Set host, port and database and
 * credentials before the pool opens any connections.
 * @author Wizadi / Muharrem U�urelli
 */

public class PgSQLConnectionOptions extends SQLConnectionOptions {

	private static final long serialVersionUID = -3887855225693066470L;

	/** TLS. */
	private boolean ssl;

	/** TLS factory. */
	private String sslFactory;

	/** TLS mode. */
	private SslMode sslMode;

	/** TLS cert. */
	private String sslCert;

	/** TLS key. */
	private String sslKey;

	/** TLS root cert. */
	private String sslRootCert;

	/** TLS host name verifier. */
	private String sslHostNameVerifier;

	/** TLS password callback. */
	private String sslPasswordCallback;

	/** TLS password. */
	private String sslPassword;

	/** Login timeout. */
	private int loginTimeout;

	/** Connect time out. */
	private int connectTimeOut;

	/** Socket timeout in milliseconds. */
	private int socketTimeout;

	/** Creates PostgreSQL connection settings with the adapter defaults. */
	public PgSQLConnectionOptions() {
		super();
	}

	/** Builds the PostgreSQL JDBC URL and collects the endpoint and driver settings. */
	@Override
	public void buildURL() {
		try {
			if (getUser() != null) {
				getConfigurationProperties().setProperty("user", getUser());
			}

			if (getPassword() != null) {
				getConfigurationProperties().setProperty("password", getPassword().toString());
			}
			if (isSsl()) {
				Properties properties = getConfigurationProperties();
				properties.setProperty("ssl", "true");
				setIfNotNull(properties, "sslfactory", getSslFactory());
				SslMode mode = getSslMode();
				if (mode != null) {
					properties.setProperty("sslmode", mode.value);
				}
				setIfNotNull(properties, "sslcert", getSslCert());
				setIfNotNull(properties, "sslkey", getSslKey());
				setIfNotNull(properties, "sslrootcert", getSslRootCert());
				setIfNotNull(properties, "sslhostnameverifier", getSslHostNameVerifier());
				setIfNotNull(properties, "sslpasswordcallback", getSslPasswordCallback());
				setIfNotNull(properties, "sslpassword", getSslPassword());
			}

			if (getConnectTimeOut() != 0) {
				getConfigurationProperties().setProperty("connectTimeout", String.valueOf(getConnectTimeOut()));
			}

			if (getSocketTimeout() != 0) {
				getConfigurationProperties().setProperty("socketTimeout", String.valueOf(getSocketTimeout()));
			}

			setConnectionURL("jdbc:postgresql://" + getHost() + ":" + String.valueOf(getPort()) + "/" + getDatabase());
		} catch (Exception e2) {
			e2.printStackTrace();
			throw e2;
		}

	}

	private static void setIfNotNull(Properties properties, String key, String value) {
		if (value != null) {
			properties.setProperty(key, value);
		}
	}

	/** {@return the currently configured driver properties} */
	@Override
	public Properties getConfigurationProperties() {
		if (super.getConfigurationProperties() == null) {
			Properties defaultProperties = new Properties();
			super.setConfigurationProperties(defaultProperties);
		}
		return super.getConfigurationProperties();
	}

	@Override
	public PgSQLConnectionOptions setHost(String host) {
		return (PgSQLConnectionOptions) super.setHost(host);
	}

	@Override
	public PgSQLConnectionOptions setPort(int port) {
		return (PgSQLConnectionOptions) super.setPort(port);
	}

	@Override
	public PgSQLConnectionOptions setUser(String user) {
		return (PgSQLConnectionOptions) super.setUser(user);
	}

	@Override
	public PgSQLConnectionOptions setPassword(String password) {
		return (PgSQLConnectionOptions) super.setPassword(password);
	}

	@Override
	public PgSQLConnectionOptions setDatabase(String database) {
		return (PgSQLConnectionOptions) super.setDatabase(database);
	}

	/**
	 * Get ssl
	 * <p>
	 * Connect using SSL. The server must have been compiled with SSL support. This
	 * property does not need a value associated with it. The mere presence of it
	 * specifies a SSL connection. However, for compatibility with future versions,
	 * the value "true" is preferred. For more information see
	 * <p>
	 * <a href="https://jdbc.postgresql.org/documentation/head/ssl.html">
	 * Using SSL. </a>
	 * <p>
	 * Setting up the certificates and keys for ssl connection can be tricky see
	 * <a href=
	 * "https://github.com/pgjdbc/pgjdbc/blob/master/certdir/README.md"> The test
	 * documentation </a> or detailed examples.
	 *
	 * @return whether TLS is set
	 */
	public boolean isSsl() {
		return ssl;
	}

	/**
	 * Set ssl
	 * <p>
	 * Connect using SSL. The server must have been compiled with SSL support. This
	 * property does not need a value associated with it. The mere presence of it
	 * specifies a SSL connection. However, for compatibility with future versions,
	 * the value "true" is preferred. For more information see
	 * <p>
	 * <a href="https://jdbc.postgresql.org/documentation/head/ssl.html">
	 * Using SSL. </a>
	 * <p>
	 * Setting up the certificates and keys for ssl connection can be tricky see
	 * <a href=
	 * "https://github.com/pgjdbc/pgjdbc/blob/master/certdir/README.md"> The test
	 * documentation </a> or detailed examples.
	 *
	 * @param ssl new TLS
	 */
	public void setSsl(boolean ssl) {
		this.ssl = ssl;
	}

	/**
	 * Get sslFactory
	 * <p>
	 * The provided value is a class name to use as the SSLSocketFactory when
	 * establishing a SSL connection. For more information see the section called
	 * <a href=
	 * "https://jdbc.postgresql.org/documentation/head/ssl-factory.html"> �Custom
	 * SSLSocketFactory�</a>. defaults to LibPQFactory
	 *
	 * @return the TLS factory
	 */
	public String getSslFactory() {
		return sslFactory;
	}

	/**
	 * Set sslFactory
	 * <p>
	 * The provided value is a class name to use as the SSLSocketFactory when
	 * establishing a SSL connection. For more information see the section called
	 * <a href=
	 * "https://jdbc.postgresql.org/documentation/head/ssl-factory.html"> �Custom
	 * SSLSocketFactory�</a>. defaults to LibPQFactory
	 *
	 * @param sslFactory new TLS factory
	 */
	public void setSslFactory(String sslFactory) {
		this.sslFactory = sslFactory;
	}

	/**
	 * Get sslMode
	 * <p>
	 * possible values include disable, allow, prefer, require, verify-ca and
	 * verify-full . require, allow and prefer all default to a non validating SSL
	 * factory and do not check the validity of the certificate or the host name.
	 * verify-ca validates the certificate, but does not verify the hostname.
	 * verify-full will validate that the certificate is correct and verify the host
	 * connected to has the same hostname as the certificate.
	 * <p>
	 * Setting these will necessitate storing the server certificate on the client
	 * machine see <a href
	 * ="https://jdbc.postgresql.org/documentation/head/ssl-client.html"
	 * >Configuring the client</a>for details.
	 *
	 * @return the TLS mode
	 */
	public SslMode getSslMode() {
		return sslMode;
	}

	/**
	 * Set sslMode
	 * <p>
	 * possible values include disable, allow, prefer, require, verify-ca and
	 * verify-full . require, allow and prefer all default to a non validating SSL
	 * factory and do not check the validity of the certificate or the host name.
	 * verify-ca validates the certificate, but does not verify the hostname.
	 * verify-full will validate that the certificate is correct and verify the host
	 * connected to has the same hostname as the certificate.
	 * <p>
	 * Setting these will necessitate storing the server certificate on the client
	 * machine see <a href
	 * ="https://jdbc.postgresql.org/documentation/head/ssl-client.html"
	 * >Configuring the client</a>for details.
	 *
	 * @param sslMode new TLS mode
	 */
	public void setSslMode(SslMode sslMode) {
		this.sslMode = sslMode;
	}

	/**
	 * Get SslCert
	 * <p>
	 * Provide the full path for the certificate file. Defaults to
	 * /defaultdir/postgresql.crt It can be a PEM encoded X509v3 certificate Note:
	 * defaultdir is ${user.home}/.postgresql/ in *nix systems and
	 * %appdata%/postgresql/ on windows
	 *
	 * @return the TLS cert
	 */
	public String getSslCert() {
		return sslCert;
	}

	/**
	 * Set SslCert
	 * <p>
	 * Provide the full path for the certificate file. Defaults to
	 * /defaultdir/postgresql.crt It can be a PEM encoded X509v3 certificate Note:
	 * defaultdir is ${user.home}/.postgresql/ in *nix systems and
	 * %appdata%/postgresql/ on windows
	 *
	 * @param sslCert new TLS cert
	 */
	public void setSslCert(String sslCert) {
		this.sslCert = sslCert;
	}

	/**
	 * Get SslKey
	 * <p>
	 * Provide the full path for the key file. Defaults to
	 * /defaultdir/postgresql.pk8. Note: The key file must be in PKCS-8 DER format.
	 * A PEM key can be converted to DER format using the openssl command: openssl
	 * pkcs8 -topk8 -inform PEM -in my.key -outform DER -out my.key.der -v1
	 * PBE-MD5-DES
	 *
	 * @return the TLS key
	 */
	public String getSslKey() {
		return sslKey;
	}

	/**
	 * Set SslKey
	 * <p>
	 * Provide the full path for the key file. Defaults to
	 * /defaultdir/postgresql.pk8. Note: The key file must be in PKCS-8 DER format.
	 * A PEM key can be converted to DER format using the openssl command: openssl
	 * pkcs8 -topk8 -inform PEM -in my.key -outform DER -out my.key.der -v1
	 * PBE-MD5-DES
	 *
	 * @param sslKey new TLS key
	 */
	public void setSslKey(String sslKey) {
		this.sslKey = sslKey;
	}

	/**
	 * Get SslRootCert
	 * <p>
	 * File name of the SSL root certificate. Defaults to defaultdir/root.crt It can
	 * be a PEM encoded X509v3 certificate
	 *
	 * @return the TLS root cert
	 */
	public String getSslRootCert() {
		return sslRootCert;
	}

	/**
	 * Set SslRootCert
	 * <p>
	 * File name of the SSL root certificate. Defaults to defaultdir/root.crt It can
	 * be a PEM encoded X509v3 certificate
	 *
	 * @param sslRootCert new TLS root cert
	 */
	public void setSslRootCert(String sslRootCert) {
		this.sslRootCert = sslRootCert;
	}

	/**
	 * Get SslHostNameVerifier
	 * <p>
	 * Class name of hostname verifier. Defaults to using
	 * org.postgresql.ssl.PGjdbcHostnameVerifier
	 *
	 * @return the TLS host name verifier
	 */
	public String getSslHostNameVerifier() {
		return sslHostNameVerifier;
	}

	/**
	 * Set SslHostNameVerifier
	 * <p>
	 * Class name of hostname verifier. Defaults to using
	 * org.postgresql.ssl.PGjdbcHostnameVerifier
	 *
	 * @param sslHostNameVerifier new TLS host name verifier
	 */
	public void setSslHostNameVerifier(String sslHostNameVerifier) {
		this.sslHostNameVerifier = sslHostNameVerifier;
	}

	/**
	 * Get SslPasswordCallback
	 * <p>
	 * Class name of the SSL password provider. Defaults to
	 * org.postgresql.ssl.jdbc4.LibPQFactory.ConsoleCallbackHandler
	 *
	 * @return the TLS password callback
	 */
	public String getSslPasswordCallback() {
		return sslPasswordCallback;
	}

	/**
	 * Set SslPasswordCallback
	 * <p>
	 * Class name of the SSL password provider. Defaults to
	 * org.postgresql.ssl.jdbc4.LibPQFactory.ConsoleCallbackHandler
	 *
	 * @param sslPasswordCallback new TLS password callback
	 */
	public void setSslPasswordCallback(String sslPasswordCallback) {
		this.sslPasswordCallback = sslPasswordCallback;
	}

	/**
	 * Get SslPassword
	 * <p>
	 * If provided will be used by ConsoleCallbackHandler
	 *
	 * @return the TLS password
	 */
	public String getSslPassword() {
		return sslPassword;
	}

	/**
	 * Set SslPassword
	 * <p>
	 * If provided will be used by ConsoleCallbackHandler
	 *
	 * @param sslPassword new TLS password
	 */
	public void setSslPassword(String sslPassword) {
		this.sslPassword = sslPassword;
	}

	/**
	 * Get LoginTimeout
	 * <p>
	 * Specify how long to wait for establishment of a database connection. The
	 * timeout is specified in seconds.
	 *
	 * @return the login timeout
	 */
	public int getLoginTimeout() {
		return loginTimeout;
	}

	/**
	 * Set LoginTimeout
	 * <p>
	 * Specify how long to wait for establishment of a database connection. The
	 * timeout is specified in seconds.
	 *
	 * @param loginTimeout new login timeout
	 */
	public void setLoginTimeout(int loginTimeout) {
		this.loginTimeout = loginTimeout;
	}

	/**
	 * Get ConnectTimeOut
	 * <p>
	 * The timeout value used for socket connect operations. If connecting to the
	 * server takes longer than this value, the connection is broken. The timeout is
	 * specified in seconds and a value of zero means that it is disabled.
	 *
	 * @return the connect time out
	 */
	public int getConnectTimeOut() {
		return connectTimeOut;
	}

	/**
	 * Set ConnectTimeOut
	 * <p>
	 * The timeout value used for socket connect operations. If connecting to the
	 * server takes longer than this value, the connection is broken. The timeout is
	 * specified in seconds and a value of zero means that it is disabled.
	 *
	 * @param connectTimeOut new connect time out
	 */
	public void setConnectTimeOut(int connectTimeOut) {
		this.connectTimeOut = connectTimeOut;
	}

	/**
	 * Get SocketTimeout
	 * <p>
	 * The timeout value used for socket read operations. If reading from the server
	 * takes longer than this value, the connection is closed. This can be used as
	 * both a brute force global query timeout and a method of detecting network
	 * problems. The timeout is specified in seconds and a value of zero means that
	 * it is disabled.
	 *
	 * @return the socket timeout in milliseconds
	 */
	public int getSocketTimeout() {
		return socketTimeout;
	}

	/**
	 * Set SocketTimeout
	 * <p>
	 * The timeout value used for socket read operations. If reading from the server
	 * takes longer than this value, the connection is closed. This can be used as
	 * both a brute force global query timeout and a method of detecting network
	 * problems. The timeout is specified in seconds and a value of zero means that
	 * it is disabled.
	 *
	 * @param socketTimeout socket timeout in milliseconds
	 */
	public void setSocketTimeout(int socketTimeout) {
		this.socketTimeout = socketTimeout;
	}

}
