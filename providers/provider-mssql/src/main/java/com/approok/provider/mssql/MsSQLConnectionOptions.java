package com.approok.provider.mssql;

import java.util.Properties;

import com.approok.provider.core.sql.SQLConnectionOptions;

/**
 * Mutable settings for a SQL Server connection. Set host and port and
 * credentials before the pool opens any connections.
 * @author Wizadi / Muharrem U�urelli
 */

public class MsSQLConnectionOptions extends SQLConnectionOptions {

	private static final long serialVersionUID = -6797714344801858558L;
	/** Default charset. */
	public static final String DEFAULT_CHARSET = "utf8mb4";
	/** Default use affected rows. */
	public static final boolean DEFAULT_USE_AFFECTED_ROWS = false;
	/** Default time zone. */
	public static final String DEFAULT_TIME_ZONE = "UTC";
	/** Default character encoding. */
	public static final String DEFAULT_CHARACTER_ENCODING = "UTF-8";

	/** Server name. */
	private String serverName;
	/** Port number. */
	private int portNumber = -1;
	/** Server name as ace. */
	private boolean serverNameAsACE;
	/** Server spn. */
	private String serverSpn;
	/** Application intent. */
	private ApplicationIntent applicationIntent;
	/** Application name. */
	private String applicationName;
	/** Authentication. */
	private Authentication authentication;
	/** Authentication scheme. */
	private AuthenticationScheme authenticationScheme;
	/** Cancel query timeout. */
	private int cancelQueryTimeout = -1;
	/** Column encryption setting. */
	private String columnEncryptionSetting;
	/** Domain name. */
	private String domainName;
	/** Instance name. */
	private String instanceName;
	/** Integrated security. */
	private boolean integratedSecurity;
	/** Key store authentication. */
	private String keyStoreAuthentication;
	/** Key store location. */
	private String keyStoreLocation;
	/** Key store secret. */
	private String keyStoreSecret;
	/** Lock timeout. */
	private int lockTimeout = -1;
	/** Login timeout. */
	private int loginTimeout = 15;
	/** Query timeout. */
	private int queryTimeout = -1;
	/** Socket timeout in milliseconds. */
	private long socketTimeout = -1;
	/** TLS protocol. */
	private String sslProtocol;

	/** Creates SQL Server connection settings with the adapter defaults. */
	public MsSQLConnectionOptions() {
		super();
		setPort(1433);
	}

	/**
	 * Builds the Microsoft JDBC URL and assembles SQL Server driver properties from this
	 * configuration.
	 */
	@Override
	public void buildURL() {
		try {

			if (getDatabase() != null) {
				getConfigurationProperties().setProperty("databaseName", getDatabase());
			}

			if (getUser() != null) {
				getConfigurationProperties().setProperty("userName", getUser());
			}

			if (getPassword() != null) {
				getConfigurationProperties().setProperty("password", getPassword().toString());
			}

			if (getServerName() != null) {
				getConfigurationProperties().setProperty("serverName", getServerName());
			}

			if (getPortNumber() != -1) {
				getConfigurationProperties().setProperty("portNumber", String.valueOf(getPortNumber()));
			}

			if (isServerNameAsACE()) {
				getConfigurationProperties().setProperty("serverNameAsACE", String.valueOf(isServerNameAsACE()));
			}

			if (getServerSpn() != null) {
				getConfigurationProperties().setProperty("serverSpn", getServerSpn());
			}

			if (getApplicationIntent() != null) {
				getConfigurationProperties().setProperty("applicationIntent", getApplicationIntent().value);
			}

			if (getApplicationName() != null) {
				getConfigurationProperties().setProperty("applicationName", getApplicationName());
			}

			if (getAuthentication() != null) {
				getConfigurationProperties().setProperty("authentication", getAuthentication().value);
			}

			if (getAuthenticationScheme() != null) {
				getConfigurationProperties().setProperty("authenticationScheme", getAuthenticationScheme().value);
			}

			if (getColumnEncryptionSetting() != null) {
				getConfigurationProperties().setProperty("columnEncryptionSetting", getColumnEncryptionSetting());
			}

			if (getCancelQueryTimeout() != -1) {
				getConfigurationProperties().setProperty("cancelQueryTimeout", String.valueOf(getCancelQueryTimeout()));
			}

			if (getDomainName() != null) {
				getConfigurationProperties().setProperty("domainName", getDomainName());
			}

			if (getInstanceName() != null) {
				getConfigurationProperties().setProperty("instanceName", getInstanceName());
			}

			if (isIntegratedSecurity()) {
				getConfigurationProperties().setProperty("integratedSecurity", String.valueOf(isIntegratedSecurity()));
			}

			if (getKeyStoreAuthentication() != null) {
				getConfigurationProperties().setProperty("keyStoreAuthentication", getKeyStoreAuthentication());
			}

			if (getKeyStoreLocation() != null) {
				getConfigurationProperties().setProperty("keyStoreLocation", getKeyStoreLocation());
			}

			if (getKeyStoreSecret() != null) {
				getConfigurationProperties().setProperty("keyStoreSecret", getKeyStoreSecret());
			}

			if (getLockTimeout() != -1) {
				getConfigurationProperties().setProperty("lockTimeout", String.valueOf(getLockTimeout()));
			}

			if (getLoginTimeout() != -1) {
				getConfigurationProperties().setProperty("loginTimeout", String.valueOf(getLoginTimeout()));
			}

			if (getQueryTimeout() != -1) {
				getConfigurationProperties().setProperty("queryTimeout", String.valueOf(getQueryTimeout()));
			}

			if (getSocketTimeout() != -1) {
				getConfigurationProperties().setProperty("socketTimeout", String.valueOf(getSocketTimeout()));
			}

			if (getSslProtocol() != null) {
				getConfigurationProperties().setProperty("sslProtocol", getSslProtocol());
			}

			if (getServerName() == null) {
				setConnectionURL("jdbc:sqlserver://" + getHost() + ":" + String.valueOf(getPort()));
			} else {
				setConnectionURL("jdbc:sqlserver://;");
			}

		} catch (Exception e2) {
			e2.printStackTrace();
			throw e2;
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
	public String getHost() {
		return super.getHost();
	}

	@Override
	public MsSQLConnectionOptions setHost(String host) {
		return (MsSQLConnectionOptions) super.setHost(host);
	}

	@Override
	public int getPort() {
		return super.getPort();
	}

	@Override
	public MsSQLConnectionOptions setPort(int port) {
		return (MsSQLConnectionOptions) super.setPort(port);
	}

	@Override
	public String getUser() {
		return super.getUser();
	}

	@Override
	public MsSQLConnectionOptions setUser(String user) {
		return (MsSQLConnectionOptions) super.setUser(user);
	}

	@Override
	public MsSQLConnectionOptions setPassword(String password) {
		return (MsSQLConnectionOptions) super.setPassword(password);
	}

	@Override
	public String getDatabase() {

		return super.getDatabase();
	}

	@Override
	public MsSQLConnectionOptions setDatabase(String database) {
		return (MsSQLConnectionOptions) super.setDatabase(database);
	}

	/**
	 * Get ServerName
	 * <p>
	 * The computer running SQL Server. You can also specify the Virtual Network
	 * Name of a AlwaysOn Availability Groups availability group. See <a href
	 * ="https://docs.microsoft.com/en-us/sql/connect/jdbc/jdbc-driver-support-for-high-availability-disaster-recovery?view=sql-server-ver15"
	 * >JDBC driver support for High Availability, disaster recovery</a> for more
	 * information.
	 *
	 * @return the server name
	 */
	public String getServerName() {
		return serverName;
	}

	/**
	 * Set ServerName
	 * <p>
	 * The computer running SQL Server. You can also specify the Virtual Network
	 * Name of a AlwaysOn Availability Groups availability group. See <a href
	 * ="https://docs.microsoft.com/en-us/sql/connect/jdbc/jdbc-driver-support-for-high-availability-disaster-recovery?view=sql-server-ver15"
	 * >JDBC driver support for High Availability, disaster recovery</a> for more
	 * information.
	 *
	 * @param serverName new server name
	 */
	public void setServerName(String serverName) {
		this.serverName = serverName;
	}

	/**
	 * Get PortNumber
	 * <p>
	 * The port where SQL Server is listening. If the port number is specified in
	 * the connection string, no request to SQLbrowser is made. When the port and
	 * instanceName are both specified, the connection is made to the specified
	 * port. However, the instanceName is validated and an error is thrown if it
	 * does not match the port. <b>Important: We recommend that the port number is
	 * always specified, as this is more secure than using SQLbrowser.</b>
	 *
	 * @return the port number
	 */
	public int getPortNumber() {
		return portNumber;
	}

	/**
	 * Set PortNumber
	 * <p>
	 * The port where SQL Server is listening. If the port number is specified in
	 * the connection string, no request to SQLbrowser is made. When the port and
	 * instanceName are both specified, the connection is made to the specified
	 * port. However, the instanceName is validated and an error is thrown if it
	 * does not match the port. <b>Important: We recommend that the port number is
	 * always specified, as this is more secure than using SQLbrowser.</b>
	 *
	 * @param portNumber new port number
	 */
	public void setPortNumber(int portNumber) {
		this.portNumber = portNumber;
	}

	/**
	 * Get ServerNameAsACE Beginning with Microsoft JDBC Driver 6.0 for SQL Server,
	 * set to "true" to indicate that the driver should translate the Unicode server
	 * name to ASCII compatible encoding (Punycode) for the connection. If this
	 * setting is false, the driver connects using the server name as provided by
	 * the user. See <a href=
	 * "https://docs.microsoft.com/en-us/sql/connect/jdbc/international-features-of-the-jdbc-driver?view=sql-server-ver15"
	 * > International features of the JDBC driver</a> for more details.
	 *
	 * @return Boolean
	 */

	public boolean isServerNameAsACE() {
		return serverNameAsACE;
	}

	/**
	 * Set ServerNameAsACE Beginning with Microsoft JDBC Driver 6.0 for SQL Server,
	 * set to "true" to indicate that the driver should translate the Unicode server
	 * name to ASCII compatible encoding (Punycode) for the connection. If this
	 * setting is false, the driver connects using the server name as provided by
	 * the user. See <a href=
	 * "https://docs.microsoft.com/en-us/sql/connect/jdbc/international-features-of-the-jdbc-driver?view=sql-server-ver15"
	 * > International features of the JDBC driver</a> for more details.
	 *
	 * @param serverNameAsACE new server name as ace
	 */
	public void setServerNameAsACE(boolean serverNameAsACE) {
		this.serverNameAsACE = serverNameAsACE;
	}

	/**
	 * Get ServerSpn
	 * <p>
	 * Beginning in Microsoft JDBC Driver 4.2 for SQL Server, this optional property
	 * can be used to specify the Service Principal Name (SPN) for a Java Kerberos
	 * connection. It is used in conjunction with authenticationScheme. To specify
	 * the SPN, it can be in the form of: "MSSQLSvc/fqdn:port@REALM" where fqdn is
	 * the fully qualified domain name, port is the port number, and REALM is the
	 * Kerberos realm of the SQL Server in upper-case letters. Note: the @REALM is
	 * optional if the default realm of the client (as specified in the Kerberos
	 * configuration) is the same as the Kerberos realm for the SQL Server. For more
	 * information on using serverSpn with Java Kerberos, see <a href=
	 * "https://docs.microsoft.com/en-us/sql/connect/jdbc/using-kerberos-integrated-authentication-to-connect-to-sql-server?view=sql-server-ver15">Using
	 * Kerberos integrated authentication to connect to SQL Server.</a>
	 *
	 * @return the server spn
	 */

	public String getServerSpn() {
		return serverSpn;
	}

	/**
	 * Set ServerSpn
	 * <p>
	 * Beginning in Microsoft JDBC Driver 4.2 for SQL Server, this optional property
	 * can be used to specify the Service Principal Name (SPN) for a Java Kerberos
	 * connection. It is used in conjunction with authenticationScheme. To specify
	 * the SPN, it can be in the form of: "MSSQLSvc/fqdn:port@REALM" where fqdn is
	 * the fully qualified domain name, port is the port number, and REALM is the
	 * Kerberos realm of the SQL Server in upper-case letters. Note: the @REALM is
	 * optional if the default realm of the client (as specified in the Kerberos
	 * configuration) is the same as the Kerberos realm for the SQL Server. For more
	 * information on using serverSpn with Java Kerberos, see <a href=
	 * "https://docs.microsoft.com/en-us/sql/connect/jdbc/using-kerberos-integrated-authentication-to-connect-to-sql-server?view=sql-server-ver15">Using
	 * Kerberos integrated authentication to connect to SQL Server.</a>
	 *
	 * @param serverSpn new server spn
	 */
	public void setServerSpn(String serverSpn) {
		this.serverSpn = serverSpn;
	}

	/**
	 * Get ApplicationIntent
	 * <p>
	 * Declares the application workload type when connecting to a server. Possible
	 * values are ReadOnly and ReadWrite. For more information, see <a href=
	 * "https://docs.microsoft.com/en-us/sql/connect/jdbc/jdbc-driver-support-for-high-availability-disaster-recovery?view=sql-server-ver15">JDBC
	 * driver support for High Availability, disaster recovery.</a>
	 *
	 * @return the application intent
	 */
	public ApplicationIntent getApplicationIntent() {
		return applicationIntent;
	}

	/**
	 * Set ApplicationIntent
	 * <p>
	 * Declares the application workload type when connecting to a server. Possible
	 * values are ReadOnly and ReadWrite. For more information, see <a href=
	 * "https://docs.microsoft.com/en-us/sql/connect/jdbc/jdbc-driver-support-for-high-availability-disaster-recovery?view=sql-server-ver15">JDBC
	 * driver support for High Availability, disaster recovery.</a>
	 *
	 * @param applicationIntent new application intent
	 */
	public void setApplicationIntent(ApplicationIntent applicationIntent) {
		this.applicationIntent = applicationIntent;
	}

	/**
	 * Get ApplicationName
	 * <p>
	 * The application name, or "Microsoft JDBC Driver for SQL Server" if no name is
	 * provided. Used to identify the specific application in various SQL Server
	 * profiling and logging tools. [&lt;=128 char]
	 *
	 * @return the application name
	 */
	public String getApplicationName() {
		return applicationName;
	}

	/**
	 * Set ApplicationName
	 * <p>
	 * The application name, or "Microsoft JDBC Driver for SQL Server" if no name is
	 * provided. Used to identify the specific application in various SQL Server
	 * profiling and logging tools. [&lt;=128 char]
	 *
	 * @param applicationName new application name
	 */
	public void setApplicationName(String applicationName) {
		this.applicationName = applicationName;
	}

	/**
	 * Get Authentication
	 * <p>
	 * Beginning with Microsoft JDBC Driver 6.0 for SQL Server, this optional
	 * property indicates which SQL authentication method to use for connection.
	 * Possible values are ActiveDirectoryIntegrated, ActiveDirectoryPassword,
	 * ActiveDirectoryMSI, SqlPassword, and the default NotSpecified. Use
	 * ActiveDirectoryIntegrated to connect to a SQL Database using integrated
	 * Windows authentication. Use ActiveDirectoryPassword to connect to a SQL
	 * Database using an Azure AD principal name and password. Use
	 * ActiveDirectoryMSI to connect to a SQL Database from inside an Azure
	 * Resource, e.g. an Azure Virtual Machine, App Service or Function App using
	 * Managed Service Identity (MSI) authentication. The two types of Managed
	 * Identities supported by the driver when using ActiveDirectoryMSI
	 * authentication mode are: 1. System-Assigned Managed Identity: Used to acquire
	 * accessToken by default. 2. User-Assigned Managed Identity: Used to acquire
	 * accessToken if the Client ID of a Managed Service Identity (MSI) is specified
	 * with the msiClientId connection property. Use SqlPassword to connect to a SQL
	 * Server using userName/user and password properties. Use NotSpecified if none
	 * of these authentication methods are needed.
	 *
	 * @return the authentication
	 */
	public Authentication getAuthentication() {
		return authentication;
	}

	/**
	 * Set Authentication
	 * <p>
	 * Beginning with Microsoft JDBC Driver 6.0 for SQL Server, this optional
	 * property indicates which SQL authentication method to use for connection.
	 * Possible values are ActiveDirectoryIntegrated, ActiveDirectoryPassword,
	 * ActiveDirectoryMSI, SqlPassword, and the default NotSpecified. Use
	 * ActiveDirectoryIntegrated to connect to a SQL Database using integrated
	 * Windows authentication. Use ActiveDirectoryPassword to connect to a SQL
	 * Database using an Azure AD principal name and password. Use
	 * ActiveDirectoryMSI to connect to a SQL Database from inside an Azure
	 * Resource, e.g. an Azure Virtual Machine, App Service or Function App using
	 * Managed Service Identity (MSI) authentication. The two types of Managed
	 * Identities supported by the driver when using ActiveDirectoryMSI
	 * authentication mode are: 1. System-Assigned Managed Identity: Used to acquire
	 * accessToken by default. 2. User-Assigned Managed Identity: Used to acquire
	 * accessToken if the Client ID of a Managed Service Identity (MSI) is specified
	 * with the msiClientId connection property. Use SqlPassword to connect to a SQL
	 * Server using userName/user and password properties. Use NotSpecified if none
	 * of these authentication methods are needed.
	 *
	 * @param authentication new authentication
	 */
	public void setAuthentication(Authentication authentication) {
		this.authentication = authentication;
	}

	/**
	 * Get AuthenticationScheme
	 * <p>
	 * Indicates which kind of integrated security you want your application to use.
	 * Possible values are JavaKerberos, NTLM, and the default NativeAuthentication.
	 * When using authenticationScheme=JavaKerberos, you must specify the fully
	 * qualified domain name (FQDN) in the serverName or serverSpn property.
	 * Otherwise, an error occurs (Server not found in Kerberos database). For more
	 * information on using authenticationScheme=JavaKerberos, see <a href
	 * ="https://docs.microsoft.com/en-us/sql/connect/jdbc/using-kerberos-integrated-authentication-to-connect-to-sql-server?view=sql-server-ver15">Using
	 * Kerberos integrated authentication to connect to SQL Server. </a> When
	 * using authenticationScheme=NTLM, you must specify the Windows domain to
	 * authenticate in using NTLM in domain or domainName property, as well as the
	 * Windows credentials in user or userName and password properties. Otherwise,
	 * an error occurs (connection properties must be specified).
	 *
	 * @return the authentication scheme
	 */
	public AuthenticationScheme getAuthenticationScheme() {
		return authenticationScheme;
	}

	/**
	 * Set AuthenticationScheme
	 * <p>
	 * Indicates which kind of integrated security you want your application to use.
	 * Possible values are JavaKerberos, NTLM, and the default NativeAuthentication.
	 * When using authenticationScheme=JavaKerberos, you must specify the fully
	 * qualified domain name (FQDN) in the serverName or serverSpn property.
	 * Otherwise, an error occurs (Server not found in Kerberos database). For more
	 * information on using authenticationScheme=JavaKerberos, see <a href
	 * ="https://docs.microsoft.com/en-us/sql/connect/jdbc/using-kerberos-integrated-authentication-to-connect-to-sql-server?view=sql-server-ver15">Using
	 * Kerberos integrated authentication to connect to SQL Server. </a> When
	 * using authenticationScheme=NTLM, you must specify the Windows domain to
	 * authenticate in using NTLM in domain or domainName property, as well as the
	 * Windows credentials in user or userName and password properties. Otherwise,
	 * an error occurs (connection properties must be specified).
	 *
	 * @param authenticationScheme new authentication scheme
	 */
	public void setAuthenticationScheme(AuthenticationScheme authenticationScheme) {
		this.authenticationScheme = authenticationScheme;
	}

	/**
	 * Get CancelQueryTimeout
	 * <p>
	 * Beginning with Microsoft JDBC Driver 6.4 for SQL Server, this property can be
	 * used to cancel queryTimeout set on the connection. Query execution hangs and
	 * does not throw exception if TCP connection to SQL Server is silently dropped.
	 * This property is only applicable if 'queryTimeout' is also set on the
	 * connection. The driver waits the total amount of cancelQueryTimeout +
	 * queryTimeout seconds, to drop the connection and close the channel. The
	 * default value for this property is -1 and behavior is to wait indefinitely.
	 *
	 * @return the cancel query timeout
	 */
	public int getCancelQueryTimeout() {
		return cancelQueryTimeout;
	}

	/**
	 * Set CancelQueryTimeout
	 * <p>
	 * Beginning with Microsoft JDBC Driver 6.4 for SQL Server, this property can be
	 * used to cancel queryTimeout set on the connection. Query execution hangs and
	 * does not throw exception if TCP connection to SQL Server is silently dropped.
	 * This property is only applicable if 'queryTimeout' is also set on the
	 * connection. The driver waits the total amount of cancelQueryTimeout +
	 * queryTimeout seconds, to drop the connection and close the channel. The
	 * default value for this property is -1 and behavior is to wait indefinitely.
	 *
	 * @param cancelQueryTimeout new cancel query timeout
	 */
	public void setCancelQueryTimeout(int cancelQueryTimeout) {
		this.cancelQueryTimeout = cancelQueryTimeout;
	}

	/**
	 * Get ColumnEncryptionSetting
	 * <p>
	 * Set to "Enabled" to use the Always Encrypted (AE) feature beginning with
	 * Microsoft JDBC Driver 6.0 for SQL Server. When AE is enabled, the JDBC driver
	 * transparently encrypts and decrypts sensitive data stored in encrypted
	 * database columns in the SQL Server. For more information about
	 * columnEncryptionSetting, see <a href=
	 * "https://docs.microsoft.com/en-us/sql/connect/jdbc/using-always-encrypted-with-the-jdbc-driver?view=sql-server-ver15">Using
	 * Always Encrypted with the JDBC driver</a> for more details. Note: Always
	 * Encrypted is available with SQL Server 2016 or later versions.
	 *
	 * @return the column encryption setting
	 */
	public String getColumnEncryptionSetting() {
		return columnEncryptionSetting;
	}

	/**
	 * Set ColumnEncryptionSetting
	 * <p>
	 * Set to "Enabled" to use the Always Encrypted (AE) feature beginning with
	 * Microsoft JDBC Driver 6.0 for SQL Server. When AE is enabled, the JDBC driver
	 * transparently encrypts and decrypts sensitive data stored in encrypted
	 * database columns in the SQL Server. For more information about
	 * columnEncryptionSetting, see <a href=
	 * "https://docs.microsoft.com/en-us/sql/connect/jdbc/using-always-encrypted-with-the-jdbc-driver?view=sql-server-ver15">Using
	 * Always Encrypted with the JDBC driver</a> for more details. Note: Always
	 * Encrypted is available with SQL Server 2016 or later versions.
	 *
	 * @param columnEncryptionSetting new column encryption setting
	 */
	public void setColumnEncryptionSetting(String columnEncryptionSetting) {
		this.columnEncryptionSetting = columnEncryptionSetting;
	}

	/**
	 * Get DomainName
	 * <p>
	 * The Windows domain to authenticate in using NTLM.
	 *
	 * @return the domain name
	 */
	public String getDomainName() {
		return domainName;
	}

	/**
	 * Set DomainName
	 * <p>
	 * The Windows domain to authenticate in using NTLM.
	 *
	 * @param domainName new domain name
	 */
	public void setDomainName(String domainName) {
		this.domainName = domainName;
	}

	/**
	 * Get InstanceName
	 * <p>
	 * The SQL Server instance name to connect to. When it is not specified, a
	 * connection is made to the default instance. For the case where both the
	 * instanceName and port are specified, see the notes for port. If you specify a
	 * Virtual Network Name in the Server connection property, you cannot use
	 * instanceName connection property. See <a href=
	 * "https://docs.microsoft.com/en-us/sql/connect/jdbc/jdbc-driver-support-for-high-availability-disaster-recovery?view=sql-server-ver15">JDBC
	 * Driver Support for High Availability, Disaster Recovery</a> for more
	 * information.
	 *
	 * @return the instance name
	 */
	public String getInstanceName() {
		return instanceName;
	}

	/**
	 * Set InstanceName
	 * <p>
	 * The SQL Server instance name to connect to. When it is not specified, a
	 * connection is made to the default instance. For the case where both the
	 * instanceName and port are specified, see the notes for port. If you specify a
	 * Virtual Network Name in the Server connection property, you cannot use
	 * instanceName connection property. See <a href=
	 * "https://docs.microsoft.com/en-us/sql/connect/jdbc/jdbc-driver-support-for-high-availability-disaster-recovery?view=sql-server-ver15">JDBC
	 * Driver Support for High Availability, Disaster Recovery</a> for more
	 * information.
	 *
	 * @param instanceName new instance name
	 */
	public void setInstanceName(String instanceName) {
		this.instanceName = instanceName;
	}

	/**
	 * Get IntegratedSecurity
	 * <p>
	 * Set to "true" to indicate that Windows credentials are used by SQL Server on
	 * Windows operating systems. If "true," the JDBC driver searches the local
	 * computer credential cache for credentials that were provided when a user
	 * signed in to the computer or network. Set to "true" (with
	 * authenticationscheme=JavaKerberos), to indicate that Kerberos credentials are
	 * used by SQL Server. For more information on Kerberos authentication, see
	 * <a href=
	 * "https://docs.microsoft.com/en-us/sql/connect/jdbc/using-kerberos-integrated-authentication-to-connect-to-sql-server?view=sql-server-ver15">Using
	 * Kerberos integrated authentication to connect to SQL Server.</a> Set to
	 * "true" (with authenticationscheme=NTLM), to indicate that NTLM credentials
	 * are used by SQL Server. If "false", the username and password must be
	 * supplied.
	 *
	 * @return whether integrated security is set
	 */
	public boolean isIntegratedSecurity() {
		return integratedSecurity;
	}

	/**
	 * Set IntegratedSecurity
	 * <p>
	 * Set to "true" to indicate that Windows credentials are used by SQL Server on
	 * Windows operating systems. If "true," the JDBC driver searches the local
	 * computer credential cache for credentials that were provided when a user
	 * signed in to the computer or network. Set to "true" (with
	 * authenticationscheme=JavaKerberos), to indicate that Kerberos credentials are
	 * used by SQL Server. For more information on Kerberos authentication, see
	 * <a href=
	 * "https://docs.microsoft.com/en-us/sql/connect/jdbc/using-kerberos-integrated-authentication-to-connect-to-sql-server?view=sql-server-ver15">Using
	 * Kerberos integrated authentication to connect to SQL Server.</a> Set to
	 * "true" (with authenticationscheme=NTLM), to indicate that NTLM credentials
	 * are used by SQL Server. If "false", the username and password must be
	 * supplied.
	 *
	 * @param integratedSecurity new integrated security
	 */
	public void setIntegratedSecurity(boolean integratedSecurity) {
		this.integratedSecurity = integratedSecurity;
	}

	/**
	 * Get KeyStoreAuthentication
	 * <p>
	 * When keyStoreAuthentication=JavaKeyStorePassword, the keyStoreLocation
	 * property identifies the path to the Java keystore file that stores the column
	 * master key to be used with Always Encrypted data. Note that the path must
	 * include the keystore filename.
	 * <p>
	 * For more information, visit <a href=
	 * "https://msdn.microsoft.com/library/mt591987%28v=sql.110%29.aspx?f=255&MSPPError=-2147217396">Using
	 * Always Encrypted with the JDBC driver.</a>
	 *
	 * @return the key store authentication
	 */
	public String getKeyStoreAuthentication() {
		return keyStoreAuthentication;
	}

	/**
	 * Set KeyStoreAuthentication
	 * <p>
	 * When keyStoreAuthentication=JavaKeyStorePassword, the keyStoreLocation
	 * property identifies the path to the Java keystore file that stores the column
	 * master key to be used with Always Encrypted data. Note that the path must
	 * include the keystore filename.
	 * <p>
	 * For more information, visit <a href=
	 * "https://msdn.microsoft.com/library/mt591987%28v=sql.110%29.aspx?f=255&MSPPError=-2147217396">Using
	 * Always Encrypted with the JDBC driver.</a>
	 *
	 * @param keyStoreAuthentication new key store authentication
	 */
	public void setKeyStoreAuthentication(String keyStoreAuthentication) {
		this.keyStoreAuthentication = keyStoreAuthentication;
	}

	/**
	 * Get KeyStoreLocation
	 * <p>
	 * When keyStoreAuthentication=JavaKeyStorePassword, the keyStoreLocation
	 * property identifies the path to the Java keystore file that stores the column
	 * master key to be used with Always Encrypted data. Note that the path must
	 * include the keystore filename.
	 * <p>
	 * For more information, visit <a href=
	 * "https://msdn.microsoft.com/library/mt591987%28v=sql.110%29.aspx?f=255&MSPPError=-2147217396">Using
	 * Always Encrypted with the JDBC driver.</a>
	 *
	 * @return the key store location
	 */
	public String getKeyStoreLocation() {
		return keyStoreLocation;
	}

	/**
	 * Set KeyStoreLocation
	 * <p>
	 * When keyStoreAuthentication=JavaKeyStorePassword, the keyStoreLocation
	 * property identifies the path to the Java keystore file that stores the column
	 * master key to be used with Always Encrypted data. Note that the path must
	 * include the keystore filename.
	 * <p>
	 * For more information, visit <a href=
	 * "https://msdn.microsoft.com/library/mt591987%28v=sql.110%29.aspx?f=255&MSPPError=-2147217396">Using
	 * Always Encrypted with the JDBC driver.</a>
	 *
	 * @param keyStoreLocation new key store location
	 */
	public void setKeyStoreLocation(String keyStoreLocation) {
		this.keyStoreLocation = keyStoreLocation;
	}

	/**
	 * Get KeyStoreSecret
	 * <p>
	 * When keyStoreAuthentication=JavaKeyStorePassword, the keyStoreSecret property
	 * identifies the password to use for the keystore as well as for the key. Note
	 * that for using the Java Key Store the keystore and the key password must be
	 * the same.
	 * <p>
	 * For more information, visit <a href=
	 * "https://msdn.microsoft.com/library/mt591987%28v=sql.110%29.aspx?f=255&MSPPError=-2147217396">Using
	 * Always Encrypted with the JDBC driver.</a>
	 *
	 * @return the key store secret
	 */
	public String getKeyStoreSecret() {
		return keyStoreSecret;
	}

	/**
	 * Set KeyStoreSecret
	 * <p>
	 * When keyStoreAuthentication=JavaKeyStorePassword, the keyStoreSecret property
	 * identifies the password to use for the keystore as well as for the key. Note
	 * that for using the Java Key Store the keystore and the key password must be
	 * the same.
	 * <p>
	 * For more information, visit <a href=
	 * "https://msdn.microsoft.com/library/mt591987%28v=sql.110%29.aspx?f=255&MSPPError=-2147217396">Using
	 * Always Encrypted with the JDBC driver.</a>
	 *
	 * @param keyStoreSecret new key store secret
	 */
	public void setKeyStoreSecret(String keyStoreSecret) {
		this.keyStoreSecret = keyStoreSecret;
	}

	/**
	 * Get LockTimeout
	 * <p>
	 * The number of milliseconds to wait before the database reports a lock
	 * time-out. The default behavior is to wait indefinitely. If it is specified,
	 * this value is the default for all statements on the connection. Note that
	 * Statement.setQueryTimeout() can be used to set the time-out for specific
	 * statements. The value can be 0, which specifies no wait.
	 *
	 * @return the lock timeout
	 */
	public int getLockTimeout() {
		return lockTimeout;
	}

	/**
	 * Set LockTimeout
	 * <p>
	 * The number of milliseconds to wait before the database reports a lock
	 * time-out. The default behavior is to wait indefinitely. If it is specified,
	 * this value is the default for all statements on the connection. Note that
	 * Statement.setQueryTimeout() can be used to set the time-out for specific
	 * statements. The value can be 0, which specifies no wait.
	 *
	 * @param lockTimeout new lock timeout
	 */
	public void setLockTimeout(int lockTimeout) {
		this.lockTimeout = lockTimeout;
	}

	/**
	 * Get LoginTimeout
	 * <p>
	 * The number of seconds the driver should wait before timing out a failed
	 * connection. A zero value indicates that the timeout is the default system
	 * timeout, which is specified as 15 seconds by default. A non-zero value is the
	 * number of seconds the driver should wait before timing out a failed
	 * connection.
	 *
	 * @return the login timeout
	 */
	public int getLoginTimeout() {
		return loginTimeout;
	}

	/**
	 * Set LoginTimeout
	 * <p>
	 * The number of seconds the driver should wait before timing out a failed
	 * connection. A zero value indicates that the timeout is the default system
	 * timeout, which is specified as 15 seconds by default. A non-zero value is the
	 * number of seconds the driver should wait before timing out a failed
	 * connection.
	 *
	 * @param loginTimeout new login timeout
	 */
	public void setLoginTimeout(int loginTimeout) {
		this.loginTimeout = loginTimeout;
	}

	/**
	 * Get QueryTimeout
	 * <p>
	 * The number of seconds to wait before a timeout has occurred on a query. The
	 * default value is -1, which means infinite timeout. Setting this to 0 also
	 * implies to wait indefinitely.
	 *
	 * @return the query timeout
	 */
	public int getQueryTimeout() {
		return queryTimeout;
	}

	/**
	 * Set QueryTimeout
	 * <p>
	 * The number of seconds to wait before a timeout has occurred on a query. The
	 * default value is -1, which means infinite timeout. Setting this to 0 also
	 * implies to wait indefinitely.
	 *
	 * @param queryTimeout new query timeout
	 */
	public void setQueryTimeout(int queryTimeout) {
		this.queryTimeout = queryTimeout;
	}

	/**
	 * Get SocketTimeout
	 * <p>
	 * The number of milliseconds to wait before a timeout is occurred on a socket
	 * read or accept. The default value is 0, which means infinite timeout.
	 *
	 * @return the socket timeout in milliseconds
	 */
	public long getSocketTimeout() {
		return socketTimeout;
	}

	/**
	 * Set SocketTimeout
	 * <p>
	 * The number of milliseconds to wait before a timeout is occurred on a socket
	 * read or accept. The default value is 0, which means infinite timeout.
	 *
	 * @param socketTimeout socket timeout in milliseconds
	 */
	public void setSocketTimeout(long socketTimeout) {
		this.socketTimeout = socketTimeout;
	}

	/**
	 * Get SslProtocol
	 * <p>
	 * Beginning with JDBC Driver 6.4 for SQL Server, this property can be used to
	 * specify the TLS protocol to be considered during secure connection. Possible
	 * values are: TLS, TLSv1, TLSv1.1, and TLSv1.2. For more information, see
	 * <a href="https://github.com/Microsoft/mssql-jdbc/wiki/SSLProtocol">
	 * SSLProtocol. </a>
	 *
	 * @return the TLS protocol
	 */
	public String getSslProtocol() {
		return sslProtocol;
	}

	/**
	 * Set SslProtocol
	 * <p>
	 * Beginning with JDBC Driver 6.4 for SQL Server, this property can be used to
	 * specify the TLS protocol to be considered during secure connection. Possible
	 * values are: TLS, TLSv1, TLSv1.1, and TLSv1.2. For more information, see
	 * <a href="https://github.com/Microsoft/mssql-jdbc/wiki/SSLProtocol">
	 * SSLProtocol. </a>
	 *
	 * @param sslProtocol new TLS protocol
	 */
	public void setSslProtocol(String sslProtocol) {
		this.sslProtocol = sslProtocol;
	}

}
