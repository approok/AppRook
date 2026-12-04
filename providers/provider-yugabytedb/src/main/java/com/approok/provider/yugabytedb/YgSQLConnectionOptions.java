package com.approok.provider.yugabytedb;

import java.util.Properties;

import com.approok.provider.core.sql.SQLConnectionOptions;

/**
 * Mutable settings for a YugabyteDB YSQL connection. Set host, port and database and
 * credentials before the pool opens any connections.
 * @author Wizadi / Muharrem U�urelli
 */

public class YgSQLConnectionOptions extends SQLConnectionOptions {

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

	/** Load balance. */
	private boolean loadBalance = true;

	/** TCP keep alive. */
	private boolean tcpKeepAlive = true;

	/** Additional endpoints. */
	private String additionalEndpoints;

	/** Geo locations. */
	private String geoLocations;

	/** Creates YugabyteDB connection settings with the adapter defaults. */
	public YgSQLConnectionOptions() {
		super();
	}

	/**
	 * Builds the YSQL JDBC URL and collects driver properties, including configured
	 * endpoint and load-balancing options.
	 */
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
				try {
					getConfigurationProperties().setProperty("ssl", String.valueOf(true));
					setPropertyIfPresent("sslfactory", getSslFactory());
					setPropertyIfPresent("sslmode", getSslMode() == null ? null : getSslMode().value);
					setPropertyIfPresent("sslcert", getSslCert());
					setPropertyIfPresent("sslkey", getSslKey());
					setPropertyIfPresent("sslrootcert", getSslRootCert());
					setPropertyIfPresent("sslhostnameverifier", getSslHostNameVerifier());
					setPropertyIfPresent("sslpasswordcallback", getSslPasswordCallback());
					setPropertyIfPresent("sslpassword", getSslPassword());

				} catch (Exception e2) {
					e2.printStackTrace();
				}

			}

			getConfigurationProperties().setProperty("tcpKeepAlive", Boolean.toString(isTcpKeepAlive()));

			if (getConnectTimeOut() != 0) {
				getConfigurationProperties().setProperty("connectTimeout", String.valueOf(getConnectTimeOut()));
			}

			if (getSocketTimeout() != 0) {
				getConfigurationProperties().setProperty("socketTimeout", String.valueOf(getSocketTimeout()));
			}
			
			getConfigurationProperties().setProperty("load-balance", String.valueOf(isLoadBalance()));
			
			if (getAdditionalEndpoints() != null) {
				getConfigurationProperties().setProperty("additionalEndpoints", getAdditionalEndpoints());
			}
			
			if (getGeoLocations() != null) {
				getConfigurationProperties().setProperty("topology-keys", getGeoLocations());
			}

			setConnectionURL("jdbc:yugabytedb://" + getHost() + ":" + String.valueOf(getPort()) + "/" + getDatabase());
		} catch (Exception e2) {
			e2.printStackTrace();
			throw e2;
		}

	}

	private void setPropertyIfPresent(String name, String value) {
		if (value != null && !value.isBlank()) {
			getConfigurationProperties().setProperty(name, value);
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
	public YgSQLConnectionOptions setHost(String host) {
		return (YgSQLConnectionOptions) super.setHost(host);
	}

	@Override
	public YgSQLConnectionOptions setPort(int port) {
		return (YgSQLConnectionOptions) super.setPort(port);
	}

	@Override
	public YgSQLConnectionOptions setUser(String user) {
		return (YgSQLConnectionOptions) super.setUser(user);
	}

	@Override
	public YgSQLConnectionOptions setPassword(String password) {
		return (YgSQLConnectionOptions) super.setPassword(password);
	}

	@Override
	public YgSQLConnectionOptions setDatabase(String database) {
		return (YgSQLConnectionOptions) super.setDatabase(database);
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

	/**
	 * Get is load-balance option status
	 * <p>
	 * To enable uniform load balancing across all servers in the cluster
	 *
	 * @return whether load balance is set
	 */
	public boolean isLoadBalance() {
		return loadBalance;
	}

	/**
	 * * Set load-balance option status
	 * <p>
	 * To enable uniform load balancing across all servers in the cluster
	 * <p>
	 * example:
	 * <p>
	 * <code>"127.0.0.2:5433,127.0.0.3:5433,127.0.0.4:5433,127.0.0.5:5433"</code>
	 *
	 * @param loadBalance new load balance
	 */
	public void setLoadBalance(boolean loadBalance) {
		this.loadBalance = loadBalance;
	}

	/** {@return whether TCP keep alive is set} */
	public boolean isTcpKeepAlive() {
		return tcpKeepAlive;
	}

	/**
	 * Sets the TCP keep alive.
	 *
	 * @param tcpKeepAlive new TCP keep alive
	 */
	public void setTcpKeepAlive(boolean tcpKeepAlive) {
		this.tcpKeepAlive = tcpKeepAlive;
	}

	/**
	 * Get additional end points
	 * <p>
	 * If you want to provide additional end points
	 * <p>
	 * example:
	 * <p>
	 * <code>"127.0.0.2:5433,127.0.0.3:5433,127.0.0.4:5433,127.0.0.5:5433"</code>
	 *
	 * @return the additional endpoints
	 */
	public String getAdditionalEndpoints() {
		return additionalEndpoints;
	}

	/**
	 * Set additional end points
	 * <p>
	 * If you want to provide additional end points
	 * <p>
	 * example:
	 * <p>
	 * <code>"127.0.0.2:5433,127.0.0.3:5433,127.0.0.4:5433,127.0.0.5:5433"</code>
	 *
	 * @param additionalEndpoints new additional endpoints
	 */
	public void setAdditionalEndpoints(String additionalEndpoints) {
		this.additionalEndpoints = additionalEndpoints;
	}

	/**
	 * Get additional GeoLocations
	 * <p>
	 * If you want to load balance between specific geo locations using topology
	 * keys
	 * <p>
	 * example:
	 * <p>
	 * "cloud1.region1.zone1,cloud1.region2.zone2"
	 *
	 * @return the geo locations
	 */
	public String getGeoLocations() {
		return geoLocations;
	}

	/**
	 *
	 * Set additional GeoLocations
	 * <p>
	 * If you want to load balance between specific geo locations using topology
	 * keys
	 * <p>
	 * example:
	 * <p>
	 * "cloud1.region1.zone1,cloud1.region2.zone2"
	 *
	 *
	 * @param geoLocations new geo locations
	 */
	public void setGeoLocations(String geoLocations) {
		this.geoLocations = geoLocations;
	}

}
