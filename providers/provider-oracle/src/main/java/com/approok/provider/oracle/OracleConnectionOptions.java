package com.approok.provider.oracle;

import java.util.Properties;

import javax.net.ssl.SSLContext;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.approok.core.tls.KeyStoreConfig;
import com.approok.core.tls.SSLContextHelper;
import com.approok.provider.core.sql.SQLConnectionOptions;

import oracle.jdbc.datasource.impl.OracleConnectionPoolDataSource;

/**
 * Mutable settings for a Oracle connection. Set host, port and service settings and
 * credentials before the pool opens any connections.
 */

public class OracleConnectionOptions extends SQLConnectionOptions {

	private static final long serialVersionUID = -208379444041924595L;

	/** URL format. */
	private OracleURLFormat urlFormat;
	/** Data source name. */
	private String dataSourceName;
	/** Description. */
	private String description;
	/** Network protocol. */
	private String networkProtocol = "tcp";
	/** Connection cache name. */
	private String connectionCacheName;
	/** Connection cache properties. */
	private Properties connectionCacheProperties;
	/** Connection caching enabled. */
	private boolean connectionCachingEnabled;
	/** Driver type. */
	private String driverType = "oci";
	/** Fast connection failover enabled. */
	private boolean fastConnectionFailoverEnabled = false;
	/** Implicit caching enabled. */
	private boolean implicitCachingEnabled = false;
	/** Exclicit caching enabled. */
	private boolean exclicitCachingEnabled = false;
	/** Login timeout. */
	private int loginTimeout;
	/** Maximum statements. */
	private int maxStatements;
	/** Name of the application service. */
	private String serviceName;
	/** Tns entry. */
	private String tnsEntry;
	/** Native xa. */
	private boolean nativeXA = false;
	/** Ons configuration. */
	private String ONSConfiguration;
	/** Single shard transaction support. */
	private boolean singleShardTransactionSupport = false;
	/** Use oracle pooled connection. */
	private boolean useOraclePooledConnection = false;

	/** TLS context. */
	@JsonIgnore
	private SSLContext sslContext;
	/** TLS key store configuration. */
	@JsonIgnore
	private KeyStoreConfig sslKeyStoreConfig;

	/** Creates Oracle connection settings with the adapter defaults. */
	public OracleConnectionOptions() {
		super();
	}

	/** Leaves URL construction to the Oracle data source used by the pool. */
	@Override
	public void buildURL() {
		try {

		} catch (Exception e2) {
			e2.printStackTrace();
			throw e2;
		}

	}

	/** {@return the currently configured driver properties} */
	@Override
	public Properties getConfigurationProperties() {
		return super.getConfigurationProperties();
	}

	@Override
	public String getHost() {
		return super.getHost();
	}

	@Override
	public OracleConnectionOptions setHost(String host) {
		return (OracleConnectionOptions) super.setHost(host);
	}

	@Override
	public int getPort() {
		return super.getPort();
	}

	@Override
	public OracleConnectionOptions setPort(int port) {
		return (OracleConnectionOptions) super.setPort(port);
	}

	@Override
	public String getUser() {
		return super.getUser();
	}

	@Override
	public OracleConnectionOptions setUser(String user) {
		return (OracleConnectionOptions) super.setUser(user);
	}

	@Override
	public String getPassword() {
		return super.getPassword();
	}

	@Override
	public OracleConnectionOptions setPassword(String password) {
		return (OracleConnectionOptions) super.setPassword(password);
	}

	@Override
	public String getDatabase() {

		return super.getDatabase();
	}

	@Override
	public OracleConnectionOptions setDatabase(String database) {
		return (OracleConnectionOptions) super.setDatabase(database);
	}

	/**
	 * Get the connection URL format
	 *
	 * Document :
	 *
	 * <a href=
	 * "https://docs.oracle.com/en/database/oracle/oracle-database/21/jajdb/index.html">
	 * URL Formats </a>
	 *
	 * @return the URL format
	 */
	public OracleURLFormat getUrlFormat() {
		return urlFormat;
	}

	/**
	 * Set the connection URL format
	 *
	 * Document :
	 *
	 * <a href=
	 * "https://docs.oracle.com/en/database/oracle/oracle-database/21/jajdb/index.html">
	 * URL Formats </a>
	 *
	 * @param urlFormat new URL format
	 */
	public void setUrlFormat(OracleURLFormat urlFormat) {
		this.urlFormat = urlFormat;
	}

	/**
	 * Gets the datasource name for this instance if set. Returns null if not set.
	 * <p>
	 * Name of the underlying data source class. For connection pooling, this is an
	 * underlying pooled connection data source class. For distributed transactions,
	 * this is an underlying XA data source class.
	 *
	 * @return the data source name
	 */
	public String getDataSourceName() {
		return dataSourceName;
	}

	/**
	 * Set the Data Source Name
	 * <p>
	 * Name of the underlying data source class. For connection pooling, this is an
	 * underlying pooled connection data source class. For distributed transactions,
	 * this is an underlying XA data source class.
	 * 
	 * @param dataSourceName DataSource Name to be set.
	 */
	public void setDataSourceName(String dataSourceName) {
		this.dataSourceName = dataSourceName;
	}

	/**
	 * Get the description of the data source.
	 *
	 * @return the description
	 */
	public String getDescription() {
		return description;
	}

	/**
	 * Set the description of the data source.
	 *
	 * @param description new description
	 */
	public void setDescription(String description) {
		this.description = description;
	}

	/**
	 * Get the network protocol
	 * <p>
	 * Network protocol for communicating with the server. For Oracle, this applies
	 * only to the JDBC Oracle Call Interface (OCI) drivers and defaults to
	 * <p>
	 * <code> "tcp"</code> .
	 *
	 * @return the network protocol
	 */
	public String getNetworkProtocol() {
		return networkProtocol;
	}

	/**
	 * Set the network protocol
	 * <p>
	 * Network protocol for communicating with the server. For Oracle, this applies
	 * only to the JDBC Oracle Call Interface (OCI) drivers and defaults to
	 * <p>
	 * <code> "tcp"</code> .
	 *
	 * @param networkProtocol new network protocol
	 */
	public void setNetworkProtocol(String networkProtocol) {
		this.networkProtocol = networkProtocol;
	}

	/**
	 * Get the name of the cache
	 * <p>
	 * This cannot be changed after the cache has been created.
	 *
	 * @return the connection cache name
	 */
	public String getConnectionCacheName() {
		return connectionCacheName;
	}

	/**
	 * Set the name of the cache
	 * <p>
	 * This cannot be changed after the cache has been created.
	 *
	 * @param connectionCacheName new connection cache name
	 */
	public void setConnectionCacheName(String connectionCacheName) {
		this.connectionCacheName = connectionCacheName;
	}

	/**
	 * Get the Connection Cache Properties
	 * <p>
	 * Specifies properties for implicit connection cache.
	 *
	 * @return the connection cache properties
	 */
	public Properties getConnectionCacheProperties() {
		return connectionCacheProperties;
	}

	/**
	 * Set the Connection Cache Properties
	 * <p>
	 * Specifies properties for implicit connection cache.
	 *
	 * @param connectionCacheProperties new connection cache properties
	 */
	public void setConnectionCacheProperties(Properties connectionCacheProperties) {
		this.connectionCacheProperties = connectionCacheProperties;
	}

	/**
	 * Get whether the connection caching is enabled
	 *
	 * @return whether connection caching enabled is set
	 */
	public boolean isConnectionCachingEnabled() {
		return connectionCachingEnabled;
	}

	/**
	 * Set the connection caching enabled
	 *
	 * @param connectionCachingEnabled new connection caching enabled
	 */
	public void setConnectionCachingEnabled(boolean connectionCachingEnabled) {
		this.connectionCachingEnabled = connectionCachingEnabled;
	}

	/**
	 * Get the driver type
	 * <p>
	 * Specifies Oracle JDBC driver type. It can be one of
	 * <ul>
	 * <li>oci</li>
	 * <li>thin</li>
	 * <li>kprb</li>
	 * </ul>
	 *
	 * @return the driver type
	 */
	public String getDriverType() {
		return driverType;
	}

	/**
	 * Set the driver type
	 * <p>
	 * Specifies Oracle JDBC driver type. It can be one of
	 * <ul>
	 * <li>oci</li>
	 * <li>thin</li>
	 * <li>kprb</li>
	 * </ul>
	 *
	 * @param driverType new driver type
	 */
	public void setDriverType(String driverType) {
		this.driverType = driverType;
	}

	/**
	 * Get whether Fast Connection Failover is Enabled
	 *
	 * @return whether fast connection failover enabled is set
	 */
	public boolean isFastConnectionFailoverEnabled() {
		return fastConnectionFailoverEnabled;
	}

	/**
	 * Set the Fast Connection Failover Enabled
	 *
	 * @param fastConnectionFailoverEnabled new fast connection failover enabled
	 */
	public void setFastConnectionFailoverEnabled(boolean fastConnectionFailoverEnabled) {
		this.fastConnectionFailoverEnabled = fastConnectionFailoverEnabled;
	}

	/**
	 *
	 * Get the current value of the implicitCachingEnabled property.
	 *
	 * @return whether implicit caching enabled is set
	 */
	public boolean isImplicitCachingEnabled() {
		return implicitCachingEnabled;
	}

	/**
	 * Sets the value of the implicitCachingEnabled property, which enables or
	 * disables the implicit statement cache. Note that this is independent of the
	 * cache size that is set with setMaxStatements().
	 * 
	 * @param implicitCachingEnabled If true, then implicit caching is enabled. If
	 *                               false, then any existing statement is purged
	 *                               and the implicit caching is disabled.
	 */
	public void setImplicitCachingEnabled(boolean implicitCachingEnabled) {
		this.implicitCachingEnabled = implicitCachingEnabled;
	}

	/**
	 * Get the maximum time in seconds that this data source will wait while
	 * attempting to connect to a database.
	 *
	 * @return the login timeout
	 */
	public int getLoginTimeout() {
		return loginTimeout;
	}

	/**
	 * Set the maximum time in seconds that this data source will wait while
	 * attempting to connect to a database.
	 *
	 * @param loginTimeout new login timeout
	 */
	public void setLoginTimeout(int loginTimeout) {
		this.loginTimeout = loginTimeout;
	}

	/**
	 * Get the maximum number of statements in the application cache.
	 *
	 * @return the maximum statements
	 */
	public int getMaxStatements() {
		return maxStatements;
	}

	/**
	 * Set the maximum number of statements in the application cache.
	 *
	 * @param maxStatements new maximum statements
	 */
	public void setMaxStatements(int maxStatements) {
		this.maxStatements = maxStatements;
	}

	/**
	 * Get the database service name for this data source.
	 *
	 * @return the name of the application service
	 */
	public String getServiceName() {
		return serviceName;
	}

	/**
	 * Set the database service name for this data source.
	 *
	 * @param serviceName name of the application service
	 */
	public void setServiceName(String serviceName) {
		this.serviceName = serviceName;
	}

	/**
	 * Get the TNS entry name.
	 * <p>
	 * The TNS entry name corresponds to the TNS entry specified in the tnsnames.ora
	 * configuration file.
	 * <p>
	 * Enable this OracleXADataSource property when using the Native XA feature with
	 * the OCI driver, to access Oracle pre-8.1.6 databases and later. If the
	 * tnsEntry property is not set when using the Native XA feature, then a
	 * SQLException with error code ORA-17207 is thrown
	 *
	 * @return the tns entry
	 */
	public String getTnsEntry() {
		return tnsEntry;
	}

	/**
	 * Set the TNS entry name.
	 * <p>
	 * The TNS entry name corresponds to the TNS entry specified in the tnsnames.ora
	 * configuration file.
	 * <p>
	 * Enable this OracleXADataSource property when using the Native XA feature with
	 * the OCI driver, to access Oracle pre-8.1.6 databases and later. If the
	 * tnsEntry property is not set when using the Native XA feature, then a
	 * SQLException with error code ORA-17207 is thrown
	 *
	 * @param tnsEntry new tns entry
	 */
	public void setTnsEntry(String tnsEntry) {
		this.tnsEntry = tnsEntry;
	}

	/**
	 * Get whether is native XA
	 * <p>
	 * Allows an OracleXADataSource using the Native XA feature with the OCI driver,
	 * to access Oracle pre-8.1.6 databases and later. If the nativeXA property is
	 * enabled, be sure to set the tnsEntry property as well. This property is only
	 * for OracleXADatasource.
	 * <p>
	 * This DataSource property defaults to false.
	 *
	 * @return whether native xa is set
	 */
	public boolean isNativeXA() {
		return nativeXA;
	}

	/**
	 * Set whether is native XA
	 * <p>
	 * Allows an OracleXADataSource using the Native XA feature with the OCI driver,
	 * to access Oracle pre-8.1.6 databases and later. If the nativeXA property is
	 * enabled, be sure to set the tnsEntry property as well. This property is only
	 * for OracleXADatasource.
	 * <p>
	 * This DataSource property defaults to false.
	 *
	 * @param nativeXA new native xa
	 */
	public void setNativeXA(boolean nativeXA) {
		this.nativeXA = nativeXA;
	}

	/**
	 * Get the ONS configuration string that is used to remotely subscribe to
	 * FAN/ONS events.
	 *
	 * @return the ons configuration
	 */
	public String getONSConfiguration() {
		return ONSConfiguration;
	}

	/**
	 * Set the ONS configuration string that is used to remotely subscribe to
	 * FAN/ONS events.
	 *
	 * @param oNSConfiguration new ons configuration
	 */
	public void setONSConfiguration(String oNSConfiguration) {
		ONSConfiguration = oNSConfiguration;
	}

	/**
	 * Gets the current value of the explicitCachingEnabled property.
	 *
	 * @return whether exclicit caching enabled is set
	 */
	public boolean isExclicitCachingEnabled() {
		return exclicitCachingEnabled;
	}

	/**
	 * Sets the value of the explicitCachingEnabled property, which enables or
	 * disables the explicit cache.
	 *
	 * @param exclicitCachingEnabled new exclicit caching enabled
	 */
	public void setExclicitCachingEnabled(boolean exclicitCachingEnabled) {
		this.exclicitCachingEnabled = exclicitCachingEnabled;
	}

	/**
	 * Gets single shard transaction support in auto commit OFF mode.
	 * <p>
	 * Default value is false. Only used for the sharding driver.
	 *
	 * @return whether single shard transaction support is set
	 */

	public boolean isSingleShardTransactionSupport() {
		return singleShardTransactionSupport;
	}

	/**
	 * Sets single shard transaction support in auto commit OFF mode.
	 * <p>
	 * Default value is false. Only used for the sharding driver.
	 *
	 * @param singleShardTransactionSupport new single shard transaction support
	 */
	public void setSingleShardTransactionSupport(boolean singleShardTransactionSupport) {
		this.singleShardTransactionSupport = singleShardTransactionSupport;
	}

	/** {@return the caller-supplied TLS context, or null if unset} */
	public SSLContext getSslContext() {

		return sslContext;
	}

	/**
	 * Stores the TLS context selected for connections.
	 * @param sslContext context configured by the caller
	 */
	public void setSslContext(SSLContext sslContext) {
		this.sslContext = sslContext;
	}

	/** {@return the configured key store settings used to initialize TLS, or null if unset} */
	public KeyStoreConfig getSslKeyStoreConfig() {

		return sslKeyStoreConfig;
	}

	/**
	 * Get the SSL keystore config
	 *
	 * @param sslKeyStoreConfig new TLS key store configuration
	 */
	public void setSslKeyStoreConfig(KeyStoreConfig sslKeyStoreConfig) {
		if (getSslKeyStoreConfig() != null) {
			try {

				setSslContext(SSLContextHelper.createSSLContext(sslKeyStoreConfig,null,null));
			} catch (Exception e) {
				e.printStackTrace();
			}

		}
		this.sslKeyStoreConfig = sslKeyStoreConfig;
	}

	/**
	 * Gets Oracle pooled connection is used or not
	 * <p>
	 * If true the {@link OracleConnectionPool} uses the
	 * {@link OracleConnectionPoolDataSource} mechanism
	 *
	 * @return whether use oracle pooled connection is set
	 */
	public boolean isUseOraclePooledConnection() {
		return useOraclePooledConnection;
	}

	/**
	 * Sets Oracle pooled connection is used or not
	 * <p>
	 * If true the {@link OracleConnectionPool} uses the
	 * {@link OracleConnectionPoolDataSource} mechanism
	 *
	 * @param useOraclePooledConnection new use oracle pooled connection
	 */
	public void setUseOraclePooledConnection(boolean useOraclePooledConnection) {
		this.useOraclePooledConnection = useOraclePooledConnection;
	}

}
