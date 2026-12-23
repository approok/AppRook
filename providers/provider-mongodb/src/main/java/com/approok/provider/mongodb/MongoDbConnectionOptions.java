package com.approok.provider.mongodb;

import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import javax.net.ssl.SSLContext;

import org.bson.UuidRepresentation;

import com.fasterxml.jackson.annotation.JsonGetter;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import com.mongodb.AuthenticationMechanism;
import com.mongodb.ReadPreference;
import com.mongodb.connection.SocketSettings;
import com.mongodb.connection.SslSettings;
import com.mongodb.connection.StreamFactory;
import com.mongodb.connection.StreamFactoryFactory;
import com.approok.core.Arguments;
import com.approok.core.json.JsonObject;
import com.approok.core.tls.KeyStoreConfig;
import com.approok.core.tls.SSLContextHelper;
import com.approok.provider.core.nosql.NoSQLConnectionOptions;

/**
 * Endpoint, topology, timeout and credential settings consumed by the MongoDB pool.
 * Configure these settings before the shared driver client is initialized.
 * @author muhar
 */
public class MongoDbConnectionOptions extends NoSQLConnectionOptions {

	/** Creates a mongo db connection options with its default settings. */
	public MongoDbConnectionOptions() {
	}

	private static final long serialVersionUID = 2009104379148882398L;
	/** Hosts. */
	private List<String> hosts;
	/** Settings for opening a connection. */
	protected List<Properties> mConnectionOptions;
	/** Settings passed to the underlying implementation. */
	protected String mProperties = "";

	/** Authentication db. */
	private String authenticationDb = null;
	/** Maximum pool size. */
	private int maxPoolSize = 100;
	/** Minimum pool size. */
	private int minPoolSize = 0;
	/** Wait queue timeout in milliseconds. */
	private int waitQueueTimeoutMS;
	/** Server selection timeout in milliseconds. */
	private int serverSelectionTimeoutMS = 2 * 60 * 1000;
	/** Local threshold in milliseconds. */
	private int localThresholdMS;
	/** Heartbeat frequency in milliseconds. */
	private int heartbeatFrequencyMS = 10 * 1000;
	/** Replica set. */
	private String replicaSet;
	// Preserve the serialized boolean fields. An unset flag differs from an explicit false.
	private boolean ssl;
	private boolean tls;
	private boolean sslConfigured;
	private boolean tlsConfigured;
	/** TLS insecure. */
	private boolean tlsInsecure;
	/** TLS invalid host name allowed. */
	private boolean sslInvalidHostNameAllowed;
	/** TLS allow invalid hostnames. */
	private boolean tlsAllowInvalidHostnames;
	/** Connect timeout in milliseconds. */
	private int connectTimeoutMS = 2 * 60 * 1000;
	/** Socket timeout in milliseconds. */
	private int socketTimeoutMS = 2 * 60 * 1000;;
	/** Maximum idle time in milliseconds. */
	private int maxIdleTimeMS = 0;
	/** Maximum life time in milliseconds. */
	private int maxLifeTimeMS = 0;
	/** Safe. */
	private boolean safe;
	/** Journal. */
	private boolean journal;
	/** W option. */
	private String wOption;
	/** Wtimeout in milliseconds. */
	private int wtimeoutMS;
	/** Read preference. */
	private String readPreference = ReadPreference.primary().getName();
	/** Read preference tags. */
	private String readPreferenceTags;
	/** Maximum staleness seconds. */
	private int maxStalenessSeconds;
	/** Auth mechanism. */
	private AuthenticationMechanism authMechanism = AuthenticationMechanism.SCRAM_SHA_1;
	/** Auth source. */
	private String authSource;
	/** Auth mechanism properties. */
	private String authMechanismProperties;
	/** App name. */
	private String appName;
	/** Compressors. */
	private String compressors;
	/** Zlib compression level. */
	private int zlibCompressionLevel;
	/** Retry writes. */
	private boolean retryWrites = true;
	/** Retry reads. */
	private boolean retryReads = true;
	/** UUID representation. */
	private String uuidRepresentation = UuidRepresentation.UNSPECIFIED.toString();
	/** Direct connection. */
	private boolean directConnection = false;
	/** Load balanced. */
	private boolean loadBalanced = false;
	/** Read timeout in milliseconds. */
	private int readTimeout = 60 * 1000;

	/** TLS context. */
	@JsonIgnore
	private SSLContext sslContext;
	/** TLS key store configuration. */
	@JsonIgnore
	private KeyStoreConfig sslKeyStoreConfig;

	/**
	 * *
	 * Return the Connection Configuration Properties
	 *
	 * Document :
	 *
	 * <a href="http://mongodb.github.io/mongo-java-driver/5.0/driver/">
	 * MongoDB Driver 5.0 Documentation Properties </a>
	 *
	 * @return Connection Configuration Properties {@link JsonObject}
	 */
	@Override
	public Properties getConfigurationProperties() {
		if (super.getConfigurationProperties() == null) {
			Properties defaultProperties = new Properties();
			super.setConfigurationProperties(defaultProperties);
		}
		return super.getConfigurationProperties();
	}

	@Override
	public MongoDbConnectionOptions setHost(String host) {
		return (MongoDbConnectionOptions) super.setHost(host);
	}

	@Override
	public MongoDbConnectionOptions setPort(int port) {
		return (MongoDbConnectionOptions) super.setPort(port);
	}

	/**
	 * Appends a replica set host and sets the credentials shared by all hosts.
	 *
	 * @param hostName host name or IP address with an explicit port, for example {@code host1:27017}
	 * @param user user name for the connection
	 * @param password password for the connection
	 * @return this mongo db connection options
	 */
	public MongoDbConnectionOptions addHost(String hostName, String user, String password) {
		try {

			Arguments.check(hostName.split(":").length == 2,
					"HostName must containts host and port Etc -> localhost:27017");

			Integer.valueOf(hostName.split(":")[1]);
			if (getHosts() == null) {
				setHosts(new ArrayList<>());
			}
			try {
				getHosts().add(hostName);
			} catch (UnsupportedOperationException e) {
				List<String> mutableHosts = new ArrayList<>(getHosts());
				mutableHosts.add(hostName);
				setHosts(mutableHosts);
			}
			if (mConnectionOptions == null) {
				mConnectionOptions = new ArrayList<>();
			}
			this.setUser(user);
			this.setPassword(password);
			return this;
		} catch (NumberFormatException e) {
			Arguments.check(hostName.split(":").length == 2, "Port must be Integer value");
		}
		return null;

	}

	/** {@return the hosts} */
	public List<String> getHosts() {
		return hosts;
	}

	/**
	 * Replaces the seed hosts used when opening a MongoDB client.
	 *
	 * @param hosts host addresses used to discover the deployment
	 * @return this mongo db connection options
	 */
	public MongoDbConnectionOptions setHosts(List<String> hosts) {
		this.hosts = hosts;
		return this;
	}

	@Override
	public MongoDbConnectionOptions setUser(String user) {
		return (MongoDbConnectionOptions) super.setUser(user);
	}

	@Override
	public MongoDbConnectionOptions setPassword(String password) {
		return (MongoDbConnectionOptions) super.setPassword(password);
	}

	/**
	 * Get the maximum number of connections in the connection pool.
	 *
	 * @return the maximum pool size
	 */
	public int getMaxPoolSize() {
		return maxPoolSize;
	}

	/**
	 * Set the maximum number of connections in the connection pool.
	 *
	 * @param maxPoolSize new maximum pool size
	 */
	public void setMaxPoolSize(int maxPoolSize) {
		this.maxPoolSize = maxPoolSize;
	}

	/**
	 * Get the maximum wait time in milliseconds that a thread may wait for a
	 * connection to become available.
	 *
	 * @return the wait queue timeout in milliseconds
	 */
	public int getWaitQueueTimeoutMS() {
		return waitQueueTimeoutMS;
	}

	/**
	 * Set the maximum wait time in milliseconds that a thread may wait for a
	 * connection to become available.
	 *
	 * @param waitQueueTimeoutMS new wait queue timeout in milliseconds
	 */
	public void setWaitQueueTimeoutMS(int waitQueueTimeoutMS) {
		this.waitQueueTimeoutMS = waitQueueTimeoutMS;
	}

	/**
	 * Get the server selection timeout in milliseconds
	 * <p>
	 * How long the driver will wait for server selection to succeed before throwing
	 * an exception
	 *
	 * @return the server selection timeout in milliseconds
	 */
	public int getServerSelectionTimeoutMS() {
		return serverSelectionTimeoutMS;
	}

	/**
	 * Set the server selection timeout in milliseconds
	 * <p>
	 * How long the driver will wait for server selection to succeed before throwing
	 * an exception
	 *
	 * @param serverSelectionTimeoutMS new server selection timeout in milliseconds
	 */
	public void setServerSelectionTimeoutMS(int serverSelectionTimeoutMS) {
		this.serverSelectionTimeoutMS = serverSelectionTimeoutMS;
	}

	/**
	 * Get the local threshold in milliseconds
	 * <p>
	 * When choosing among multiple MongoDB servers to send a request, the driver
	 * will only send that request to a server whose ping time is less than or equal
	 * to the server with the fastest ping time plus the local threshold.
	 *
	 * @return the local threshold in milliseconds
	 */
	public int getLocalThresholdMS() {
		return localThresholdMS;
	}

	/**
	 * Sets the eligible-server latency window used during server selection.
	 * @param localThresholdMS latency window in milliseconds
	 */
	public void setLocalThresholdMS(int localThresholdMS) {
		this.localThresholdMS = localThresholdMS;
	}

	/**
	 * Get the heart beat frequency in milliseconds
	 * <p>
	 * The frequency that the driver will attempt to determine the current state of
	 * each server in the cluster.
	 * <p>
	 * The default value is 10 seconds.
	 *
	 * @return the heartbeat frequency in milliseconds
	 */
	public int getHeartbeatFrequencyMS() {
		return heartbeatFrequencyMS;
	}

	/**
	 * Set the heart beat frequency in milliseconds
	 * <p>
	 * The frequency that the driver will attempt to determine the current state of
	 * each server in the cluster
	 * <p>
	 * The default value is 10 seconds.
	 *
	 * @param heartbeatFrequencyMS new heartbeat frequency in milliseconds
	 */
	public void setHeartbeatFrequencyMS(int heartbeatFrequencyMS) {
		this.heartbeatFrequencyMS = heartbeatFrequencyMS;
	}

	/**
	 * Get the Replica Set
	 * <p>
	 * Example: <code>host1:27017,host2:27017,host3:27017</code>
	 * <p>
	 * Implies that the hosts given are a seed list, and the driver will attempt to
	 * find all members of the set.
	 *
	 * @return the replica set
	 */
	public String getReplicaSet() {
		return replicaSet;
	}

	/**
	 * Set the Replica Set
	 * <p>
	 * Example: <code>host1:27017,host2:27017,host3:27017</code>
	 * <p>
	 * Implies that the hosts given are a seed list, and the driver will attempt to
	 * find all members of the set.
	 *
	 * @param replicaSet new replica set
	 */
	public void setReplicaSet(String replicaSet) {
		this.replicaSet = replicaSet;
	}

	/**
	 * Returns the same effective setting as {@link #isTls()}.
	 * @return whether the driver will use TLS
	 * @throws IllegalArgumentException if the two settings disagree
	 */
	public boolean isSsl() {
		return isTls();
	}

	/**
	 * Sets the legacy alias for {@link #setTls(boolean)}. If both are supplied they must agree.
	 * @param ssl whether to use TLS
	 */
	@JsonSetter(value = "ssl", nulls = Nulls.SKIP)
	public void setSsl(boolean ssl) {
		this.ssl = ssl;
		sslConfigured = true;
	}

	/**
	 * Resolves the TLS setting before a client is opened. The default is disabled.
	 * @return whether the driver will use TLS
	 * @throws IllegalArgumentException if the two settings disagree
	 */
	public boolean isTls() {
		validateTls();
		return tls || ssl;
	}

	/**
	 * Enables or disables TLS. If {@link #setSsl(boolean)} is also supplied the values
	 * must agree, regardless of the order in which they were set.
	 * @param tls whether to use TLS
	 */
	@JsonSetter(value = "tls", nulls = Nulls.SKIP)
	public void setTls(boolean tls) {
		this.tls = tls;
		tlsConfigured = true;
	}

	void validateTls() {
		if ((sslConfigured || ssl) && (tlsConfigured || tls) && ssl != tls) {
			throw new IllegalArgumentException("MongoDB ssl and tls must agree when both are set");
		}
	}

	// JSON round trips must not turn a missing alias into a second explicit setting.
	@JsonGetter("ssl")
	@JsonInclude(JsonInclude.Include.NON_NULL)
	private Boolean configuredSsl() {
		return sslConfigured || ssl ? ssl : null;
	}

	@JsonGetter("tls")
	@JsonInclude(JsonInclude.Include.NON_NULL)
	private Boolean configuredTls() {
		return tlsConfigured || tls ? tls : null;
	}

	/**
	 * Get the is TLS insecure
	 * <p>
	 * If connecting with TLS, this option enables insecure TLS connections.
	 * Currently this has the same effect of setting tlsAllowInvalidHostnames to
	 * true. Other mechanism for relaxing TLS security constraints must be handled
	 * in the application by customizing the <a href=
	 * "https://docs.oracle.com/en/java/javase/11/docs/api/java.base/javax/net/ssl/SSLContext.html?is-external=true">SSLContext
	 * </a>
	 *
	 * @return whether TLS insecure is set
	 */
	public boolean isTlsInsecure() {
		return tlsInsecure;
	}

	/**
	 * Set the is TLS insecure
	 * <p>
	 * If connecting with TLS, this option enables insecure TLS connections.
	 * Currently this has the same effect of setting tlsAllowInvalidHostnames to
	 * true. Other mechanism for relaxing TLS security constraints must be handled
	 * in the application by customizing the <a href=
	 * "https://docs.oracle.com/en/java/javase/11/docs/api/java.base/javax/net/ssl/SSLContext.html?is-external=true">SSLContext
	 * </a>
	 *
	 * @param tlsInsecure new TLS insecure
	 */
	public void setTlsInsecure(boolean tlsInsecure) {
		this.tlsInsecure = tlsInsecure;
	}

	/**
	 * Get the is whether TLS connection allow invalid host names
	 *
	 * @return whether TLS invalid host name allowed is set
	 */
	public boolean isSslInvalidHostNameAllowed() {
		return sslInvalidHostNameAllowed;
	}

	/**
	 * Set the is whether TLS connection allow invalid host names
	 *
	 * @param sslInvalidHostNameAllowed new TLS invalid host name allowed
	 */
	public void setSslInvalidHostNameAllowed(boolean sslInvalidHostNameAllowed) {
		this.sslInvalidHostNameAllowed = sslInvalidHostNameAllowed;
	}

	/**
	 * Get the is whether TLS connection allow invalid host names
	 * <p>
	 * Supersedes the sslInvalidHostNameAllowed option
	 *
	 * @return whether TLS allow invalid hostnames is set
	 */
	public boolean isTlsAllowInvalidHostnames() {
		return tlsAllowInvalidHostnames;
	}

	/**
	 * Set the is whether TLS connection allow invalid host names
	 * <p>
	 * Supersedes the sslInvalidHostNameAllowed option
	 *
	 * @param tlsAllowInvalidHostnames new TLS allow invalid hostnames
	 */
	public void setTlsAllowInvalidHostnames(boolean tlsAllowInvalidHostnames) {
		this.tlsAllowInvalidHostnames = tlsAllowInvalidHostnames;
	}

	/**
	 * Get the connection opening timeout in milliseconds
	 *
	 * @return the connect timeout in milliseconds
	 */
	public int getConnectTimeoutMS() {
		return connectTimeoutMS;
	}

	/**
	 * Set the connection opening timeout in milliseconds
	 *
	 * @param connectTimeoutMS new connect timeout in milliseconds
	 */
	public void setConnectTimeoutMS(int connectTimeoutMS) {
		this.connectTimeoutMS = connectTimeoutMS;
	}

	/**
	 * Get the send and receive timeout on socket in milliseconds
	 *
	 * @return the socket timeout in milliseconds
	 */
	public int getSocketTimeoutMS() {
		return socketTimeoutMS;
	}

	/**
	 * Set the send and receive timeout on socket in milliseconds
	 *
	 * @param socketTimeoutMS new socket timeout in milliseconds
	 */
	public void setSocketTimeoutMS(int socketTimeoutMS) {
		this.socketTimeoutMS = socketTimeoutMS;
	}

	/**
	 * Get the maximum idle time of a pooled connection.
	 * <p>
	 * A connection that exceeds this limit will be closed
	 *
	 * @return the maximum idle time in milliseconds
	 */
	public int getMaxIdleTimeMS() {
		return maxIdleTimeMS;
	}

	/**
	 * Set the maximum idle time of a pooled connection in milliseconds.
	 * <p>
	 * A connection that exceeds this limit will be closed
	 *
	 * @param maxIdleTimeMS new maximum idle time in milliseconds
	 */
	public void setMaxIdleTimeMS(int maxIdleTimeMS) {
		this.maxIdleTimeMS = maxIdleTimeMS;
	}

	/**
	 * Get the maximum life time of a pooled connection in milliseconds.
	 * <p>
	 * A connection that exceeds this limit will be closed
	 *
	 * @return the maximum life time in milliseconds
	 */
	public int getMaxLifeTimeMS() {
		return maxLifeTimeMS;
	}

	/**
	 * Set the maximum life time of a pooled connection in milliseconds.
	 * <p>
	 * A connection that exceeds this limit will be closed
	 *
	 * @param maxLifeTimeMS new maximum life time in milliseconds
	 */
	public void setMaxLifeTimeMS(int maxLifeTimeMS) {
		this.maxLifeTimeMS = maxLifeTimeMS;
	}

	/**
	 * Get the write operations is safe
	 * <p>
	 * true: the driver ensures that all writes are acknowledged by the MongoDB
	 * server, or else throws an exception. (see also w and wtimeoutMS).
	 * <p>
	 * false: the driver does not ensure that all writes are acknowledged by the
	 * MongoDB server.
	 *
	 * @return whether safe is set
	 */
	public boolean isSafe() {
		return safe;
	}

	/**
	 * Set the write operations is safe
	 * <p>
	 * true: the driver ensures that all writes are acknowledged by the MongoDB
	 * server, or else throws an exception. (see also w and wtimeoutMS).
	 * <p>
	 * false: the driver does not ensure that all writes are acknowledged by the
	 * MongoDB server.
	 *
	 * @param safe new safe
	 */
	public void setSafe(boolean safe) {
		this.safe = safe;
	}

	/**
	 * Get whether the driver wait to group commit to the journal file on disk.
	 * <p>
	 * true: the driver waits for the server to group commit to the journal file on
	 * <p>
	 * disk. false: the driver does not wait for the server to group commit to the
	 * journal file on disk.
	 *
	 * @return whether journal is set
	 */
	public boolean isJournal() {
		return journal;
	}

	/**
	 * Configures whether write concern requests journal acknowledgement.
	 * @param journal true to request journaling
	 */
	public void setJournal(boolean journal) {
		this.journal = journal;
	}

	/**
	 * Get the w value
	 * <p>
	 * The driver adds { w : wValue } to all write commands. Implies safe=true.
	 * wValue is typically a number, but can be any string in order to allow for
	 * specifications like "majority"
	 *
	 * @return the w option
	 */
	public String getwOption() {
		return wOption;
	}

	/**
	 * Set the w value
	 * <p>
	 * The driver adds { w : wValue } to all write commands. Implies safe=true.
	 * wValue is typically a number, but can be any string in order to allow for
	 * specifications like "majority"
	 *
	 * @param wOption w option for this operation
	 */
	public void setwOption(String wOption) {
		this.wOption = wOption;
	}

	/**
	 * Get the wtimeout option for all write commands
	 * <p>
	 * The driver adds { wtimeout : ms } to all write commands. Implies safe=true.
	 * Used in combination with w
	 *
	 * @return the wtimeout in milliseconds
	 */
	public int getWtimeoutMS() {
		return wtimeoutMS;
	}

	/**
	 * Set the wtimeout option for all write commands
	 * <p>
	 * The driver adds { wtimeout : ms } to all write commands. Implies safe=true.
	 * Used in combination with w
	 *
	 * @param wtimeoutMS new wtimeout in milliseconds
	 */
	public void setWtimeoutMS(int wtimeoutMS) {
		this.wtimeoutMS = wtimeoutMS;
	}

	/** {@return the configured driver read preference name} */
	public String getReadPreference() {
		return readPreference;
	}

	/**
	 * Sets the preference used to select servers for reads.
	 * @param readPreference driver read preference name
	 */
	public void setReadPreference(String readPreference) {
		this.readPreference = readPreference;
	}

	/**
	 * Get the read preference tags
	 * <p>
	 * A representation of a tag set as a comma-separated list of colon-separated
	 * key-value pairs, e.g. "dc:ny,rack:1". Spaces are stripped from beginning and
	 * end of all keys and values. To specify a list of tag sets, using multiple
	 * readPreferenceTags, e.g.
	 *
	 * @return the read preference tags
	 */
	public String getReadPreferenceTags() {
		return readPreferenceTags;
	}

	/**
	 *
	 * /** Set the read preference tags
	 * <p>
	 * A representation of a tag set as a comma-separated list of colon-separated
	 * key-value pairs, e.g. "dc:ny,rack:1". Spaces are stripped from beginning and
	 * end of all keys and values. To specify a list of tag sets, using multiple
	 * readPreferenceTags, e.g.
	 *
	 * @param readPreferenceTags new read preference tags
	 */
	public void setReadPreferenceTags(String readPreferenceTags) {
		this.readPreferenceTags = readPreferenceTags;
	}

	/**
	 * Get the maximum staleness in seconds.
	 * <p>
	 * For use with any non-primary read preference, the driver estimates the
	 * staleness of each secondary, based on lastWriteDate values provided in server
	 * isMaster responses, and selects only those secondaries whose staleness is
	 * less than or equal to maxStalenessSeconds. Not providing the parameter or
	 * explicitly setting it to -1 indicates that there should be no max staleness
	 * check. The maximum staleness feature is designed to prevent badly-lagging
	 * servers from being selected. The staleness estimate is imprecise and
	 * shouldn't be used to try to select "up-to-date" secondaries. The minimum
	 * value is either 90 seconds, or the heartbeat frequency plus 10 seconds,
	 * whichever is greatest.
	 *
	 * @return the maximum staleness seconds
	 */
	public int getMaxStalenessSeconds() {
		return maxStalenessSeconds;
	}

	/**
	 * Sets the configured staleness bound for eligible reads.
	 * @param maxStalenessSeconds staleness bound in seconds
	 */
	public void setMaxStalenessSeconds(int maxStalenessSeconds) {
		this.maxStalenessSeconds = maxStalenessSeconds;
	}

	/**
	 * Get the Auth Mechanism
	 *
	 * <ul>
	 * <li>MONGO-CR</li>
	 * <li>GSSAPI</li>
	 * <li>PLAIN</li>
	 * <li>MONGODB-X509</li>
	 * </ul>
	 *
	 * The authentication mechanism to use if a credential was supplied. The default
	 * is unspecified, in which case the client will pick the most secure mechanism
	 * available based
	 *
	 * @return the auth mechanism
	 */
	public AuthenticationMechanism getAuthMechanism() {
		return authMechanism;
	}

	/**
	 * Set the Auth Mechanism
	 *
	 * <ul>
	 * <li>MONGO-CR</li>
	 * <li>GSSAPI</li>
	 * <li>PLAIN</li>
	 * <li>MONGODB-AWS</li>
	 * <li>MONGODB-X509</li>
	 * </ul>
	 *
	 * The authentication mechanism to use if a credential was supplied. The default
	 * is unspecified, in which case the client will pick the most secure mechanism
	 * available based
	 *
	 * @param authMechanism new auth mechanism
	 */
	public void setAuthMechanism(AuthenticationMechanism authMechanism) {
		this.authMechanism = authMechanism;
	}

	/**
	 * Get The source of the authentication credentials.
	 * <p>
	 * This is typically the database that the credentials have been created. The
	 * value defaults to the database specified in the path portion of the
	 * connection string. If the database is specified in neither place, the default
	 * value is "admin". This option is only respected when using the MONGO-CR
	 * mechanism (the default).
	 *
	 * @return the auth source
	 */
	public String getAuthSource() {
		return authSource;
	}

	/**
	 * Set The source of the authentication credentials.
	 * <p>
	 * This is typically the database that the credentials have been created. The
	 * value defaults to the database specified in the path portion of the
	 * connection string. If the database is specified in neither place, the default
	 * value is "admin". This option is only respected when using the MONGO-CR
	 * mechanism (the default).
	 *
	 * @param authSource new auth source
	 */
	public void setAuthSource(String authSource) {
		this.authSource = authSource;
	}

	/**
	 * Get the Auth Mechanism Properties
	 * <p>
	 * <code> PROPERTY_NAME:PROPERTY_VALUE,PROPERTY_NAME2:PROPERTY_VALUE2:</code>
	 * <p>
	 * This option allows authentication mechanism properties to be set on the
	 * connection string.
	 *
	 * @return the auth mechanism properties
	 */
	public String getAuthMechanismProperties() {
		return authMechanismProperties;
	}

	/**
	 * Stores the authentication mechanism properties string.
	 * @param authMechanismProperties mechanism-specific property text
	 */
	public void setAuthMechanismProperties(String authMechanismProperties) {
		this.authMechanismProperties = authMechanismProperties;
	}

	/**
	 * Get the AppName
	 * <p>
	 * Sets the logical name of the application. The application name may be used by
	 * the client to identify the application to the server, for use in server logs,
	 * slow query logs, and profile collection.
	 *
	 * @return the app name
	 */
	public String getAppName() {
		return appName;
	}

	/**
	 * Set the AppName
	 * <p>
	 * Sets the logical name of the application. The application name may be used by
	 * the client to identify the application to the server, for use in server logs,
	 * slow query logs, and profile collection.
	 *
	 * @param appName new app name
	 */
	public void setAppName(String appName) {
		this.appName = appName;
	}

	/**
	 * Get the compressor list
	 *
	 * A comma-separated list of compressors to request from the server. The
	 * supported compressors currently are
	 * <ul>
	 * <li>'zlib'</li>
	 * <li>'snappy'</li>
	 * <li>'zstd'</li>
	 * </ul>
	 *
	 * @return the compressors
	 */
	public String getCompressors() {
		return compressors;
	}

	/**
	 * Set the compressor
	 * <p>
	 * A comma-separated list of compressors to request from the server. The
	 * supported compressors currently are
	 * <ul>
	 * <li>'zlib'</li>
	 * <li>'snappy'</li>
	 * <li>'zstd'</li>
	 * </ul>
	 *
	 * @param compressors new compressors
	 */
	public void setCompressors(String compressors) {
		this.compressors = compressors;
	}

	/**
	 * Get the compression level
	 * <p>
	 * Integer value from -1 to 9 representing the zlib compression level. Lower
	 * values will make compression faster, while higher values will make
	 * compression better.
	 *
	 * @return the zlib compression level
	 */
	public int getZlibCompressionLevel() {
		return zlibCompressionLevel;
	}

	/**
	 * Set the compression level
	 * <p>
	 * Integer value from -1 to 9 representing the zlib compression level. Lower
	 * values will make compression faster, while higher values will make
	 * compression better.
	 *
	 * @param zlibCompressionLevel new zlib compression level
	 */
	public void setZlibCompressionLevel(int zlibCompressionLevel) {
		this.zlibCompressionLevel = zlibCompressionLevel;
	}

	/**
	 * Get whether write operations are retrying
	 * <p>
	 * If true the driver will retry supported write operations if they fail due to
	 * a network error.
	 * <p>
	 * Defaults to true.
	 *
	 * @return whether retry writes is set
	 */
	public boolean isRetryWrites() {
		return retryWrites;
	}

	/**
	 * Set whether write operations are retrying
	 * <p>
	 * If true the driver will retry supported write operations if they fail due to
	 * a network error.
	 * <p>
	 * Defaults to true.
	 *
	 * @param retryWrites new retry writes
	 */
	public void setRetryWrites(boolean retryWrites) {
		this.retryWrites = retryWrites;
	}

	/**
	 * Get whether read operations are retrying
	 * <p>
	 * If true the driver will retry supported read operations if they fail due to a
	 * network error.
	 * <p>
	 * Defaults to true.
	 *
	 * @return whether retry reads is set
	 */
	public boolean isRetryReads() {
		return retryReads;
	}

	/**
	 * set whether read operations are retrying
	 * <p>
	 * If true the driver will retry supported read operations if they fail due to a
	 * network error.
	 * <p>
	 * Defaults to true.
	 *
	 * @param retryReads new retry reads
	 */
	public void setRetryReads(boolean retryReads) {
		this.retryReads = retryReads;
	}

	/**
	 * Get the UUID Representation
	 *
	 * <ul>
	 * <li>unspecified</li>
	 * <li>standard</li>
	 * <li>javaLegacy</li>
	 * <li>csharpLegacy</li>
	 * <li>pythonLegacy.
	 * </ul>
	 * See MongoClientSettings.getUuidRepresentation() for documentation of
	 * semantics of this parameter
	 *
	 * @return the UUID representation
	 */
	public String getUuidRepresentation() {
		return uuidRepresentation;
	}

	/**
	 * Set the UUID Representation
	 *
	 * <ul>
	 * <li>unspecified</li>
	 * <li>standard</li>
	 * <li>javaLegacy</li>
	 * <li>csharpLegacy</li>
	 * <li>pythonLegacy.
	 * </ul>
	 * See MongoClientSettings.getUuidRepresentation() for documentation of
	 * semantics of this parameter
	 *
	 * @param uuidRepresentation new UUID representation
	 */
	public void setUuidRepresentation(String uuidRepresentation) {
		this.uuidRepresentation = uuidRepresentation;
	}

	/**
	 * Get the Direct Connection
	 * <p>
	 * If true the driver will set the connection to be a direct connection to the
	 * host.
	 *
	 * @return whether direct connection is set
	 */
	public boolean isDirectConnection() {
		return directConnection;
	}

	/**
	 * Set the Direct Connection
	 * <p>
	 * If true the driver will set the connection to be a direct connection to the
	 * host.
	 *
	 * @param directConnection new direct connection
	 */
	public void setDirectConnection(boolean directConnection) {
		this.directConnection = directConnection;
	}

	/**
	 * Get the load balanced
	 * <p>
	 * If true the driver will assume that it's connecting to MongoDB through a load
	 * balancer.
	 *
	 * @return whether load balanced is set
	 */
	public boolean isLoadBalanced() {
		return loadBalanced;
	}

	/**
	 * Set the load balanced
	 * <p>
	 * If true the driver will assume that it's connecting to MongoDB through a load
	 * balancer.
	 *
	 * @param loadBalanced new load balanced
	 */
	public void setLoadBalanced(boolean loadBalanced) {
		this.loadBalanced = loadBalanced;
	}

	/**
	 * Get the minimum number of connections in the connection pool
	 * <p>
	 * The minimum number of connections. Those connections will be kept in the pool
	 * when idle, and the pool will ensure that it contains at least this minimum
	 * number.
	 * </p>
	 *
	 * <p>
	 * Default is 0.
	 * </p>
	 *
	 * 
	 * @return this
	 */
	public int getMinPoolSize() {
		return minPoolSize;
	}

	/**
	 * Sets the configured minimum connection count for the client pool.
	 * @param minPoolSize minimum connections
	 */
	public void setMinPoolSize(int minPoolSize) {
		this.minPoolSize = minPoolSize;
	}

	/** {@return the configured socket read timeout} */
	public int getReadTimeout() {
		return readTimeout;
	}

	/**
	 * Sets the socket read timeout passed to the driver.
	 * @param readTimeout read timeout
	 */
	public void setReadTimeout(int readTimeout) {
		this.readTimeout = readTimeout;
	}

	/** {@return the configured SSL context, or null if unset} */
	public SSLContext getSslContext() {

		return sslContext;
	}

	/**
	 * Supplies the SSL context for the driver's TLS configuration.
	 * @param sslContext application-managed SSL context
	 */
	public void setSslContext(SSLContext sslContext) {
		this.sslContext = sslContext;
	}

	/**
	 * Get the SSL keystore config
	 * <p>
	 * if {@link #isSsl()} true, the {@link SSLContext} is automatically initialized
	 *
	 * @return the TLS key store configuration
	 */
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

	/** Compatibility hook. The pool constructs driver settings from the individual options. */
	@Override
	public void buildURL() {
		// Not supported

	}

	/**
	 * Get the AuthenticationDb
	 * <p>
	 * MongoDB database that contains your user's authentication data. If you omit
	 * this parameter, the driver uses the default value "admin".
	 *
	 * @return the authentication db
	 */
	public String getAuthenticationDb() {
		return authenticationDb;
	}

	/**
	 * Set the AuthenticationDb
	 * <p>
	 * MongoDB database that contains your user's authentication data. If you omit
	 * this parameter, the driver uses the default value "admin".
	 *
	 * @param authenticationDb new authentication db
	 */
	public void setAuthenticationDb(String authenticationDb) {
		this.authenticationDb = authenticationDb;
	}
}
