package com.approok.provider.mongodb;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.bson.UuidRepresentation;

import com.mongodb.AuthenticationMechanism;
import com.mongodb.Block;
import com.mongodb.MongoClientSettings;
import com.mongodb.MongoCompressor;
import com.mongodb.MongoCredential;
import com.mongodb.ReadPreference;
import com.mongodb.ServerAddress;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.connection.ClusterConnectionMode;
import com.mongodb.connection.ClusterSettings;
import com.mongodb.connection.ConnectionPoolSettings;
import com.mongodb.connection.ConnectionPoolSettings.Builder;
import com.mongodb.connection.ServerSettings;
import com.mongodb.connection.SocketSettings;
import com.mongodb.connection.SslSettings;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.provider.core.nosql.NoSQLConnectionOptions;
import com.approok.provider.core.nosql.NoSQLConnectionPool;

/**
 * Initializes and reuses a single MongoDB client. The driver itself manages its socket
 * pool. The release callback has no effect on the shared client.
 */
public class MongoDbConnectionPool extends NoSQLConnectionPool<MongoClient> implements AutoCloseable {

	/** Creates a mongo db connection pool with default field values. */
	public MongoDbConnectionPool() {
	}

	/** Mongo client. */
	protected MongoClient mMongoClient;
	private boolean closed;

	/**
	 * Provides the cached client or initializes it on the calling thread.
	 * @param handler receives the client or an initialization failure
	 */
	@Override
	public void getConnection(Handler<AsyncResult<MongoClient>> handler) {
		AsyncResult<MongoClient> result;
		try {
			result = Future.succeededFuture(sharedClient());
		} catch (Exception e) {
			result = Future.failedFuture(e);
		}
		handler.handle(result);
	}

	/**
	 * Leaves the driver client available for reuse.
	 * @param connection client handle
	 */
	@Override
	public void releaseConnection(MongoClient connection) {
		// Not supported
	}

	/** @throws IllegalArgumentException if explicit ssl and tls settings disagree */
	@Override
	public void initConnections() {
		// Report a configuration conflict to the caller before entering the startup error handler.
		getConnectionOptions().validateTls();
		try {
			sharedClient();
		} catch (Exception e) {
			e.printStackTrace();
		}
	}

	private synchronized MongoClient sharedClient() throws Exception {
		if (closed) {
			throw new IllegalStateException("MongoDB connection pool is closed");
		}
		if (mMongoClient == null) {
			mMongoClient = createConnection();
		} else {
			getConnectionOptions().validateTls();
		}
		return mMongoClient;
	}

	/** Closes the shared client and rejects future acquisitions from this pool. */
	@Override
	public void close() {
		MongoClient client;
		synchronized (this) {
			closed = true;
			client = mMongoClient;
			mMongoClient = null;
		}
		if (client != null) {
			client.close();
		}
	}

	/**
	 * Constructs a MongoDB driver client using the configured topology, credentials and settings.
	 * @return initialized driver client
	 * @throws Exception if client construction fails
	 */
	@Override
	public MongoClient createConnection() throws Exception {
		final boolean tlsEnabled = getConnectionOptions().isTls();
		try {

			List<MongoCompressor> mongoCompressors = Collections.emptyList();

			if (getConnectionOptions().getCompressors() != null) {
				mongoCompressors = new ArrayList<>();
				for (String val : getConnectionOptions().getCompressors().split(",")) {

					switch (val) {
					case "zlib": {
						mongoCompressors.add(MongoCompressor.createZlibCompressor());
						break;
					}
					case "snappy": {
						mongoCompressors.add(MongoCompressor.createSnappyCompressor());
						break;

					}
					case "zstd": {
						mongoCompressors.add(MongoCompressor.createZstdCompressor());
						break;
					}
					}

				}
			}
			Block<ConnectionPoolSettings.Builder> connectionPoolSettings = new Block<ConnectionPoolSettings.Builder>() {

				@Override
				public void apply(Builder t) {
					t.maxSize(getConnectionOptions().getMaxPoolSize())
							.maxConnectionIdleTime(getConnectionOptions().getMaxIdleTimeMS(), TimeUnit.MILLISECONDS)
							.maxConnectionLifeTime(getConnectionOptions().getMaxLifeTimeMS(), TimeUnit.MILLISECONDS)
							.maxWaitTime(getConnectionOptions().getConnectTimeoutMS(), TimeUnit.MILLISECONDS)
							.minSize(getConnectionOptions().getMinPoolSize());

				}
			};
			connectionPoolSettings.apply(ConnectionPoolSettings.builder());

			Block<ClusterSettings.Builder> clusterSettings = new Block<ClusterSettings.Builder>() {

				@Override
				public void apply(com.mongodb.connection.ClusterSettings.Builder t) {
					List<ServerAddress> addresses = new ArrayList<ServerAddress>();
					for (String host : getConnectionOptions().getHosts()) {
						addresses.add(new ServerAddress(host.split(":")[0], Integer.valueOf(host.split(":")[1])));

					}

					t.hosts(addresses);
					t.localThreshold(getConnectionOptions().getLocalThresholdMS(), TimeUnit.MILLISECONDS);

					ClusterConnectionMode clusterConnectionMode = getConnectionOptions().isDirectConnection()
							&& addresses.size() == 1
							? ClusterConnectionMode.SINGLE
							: ClusterConnectionMode.MULTIPLE;

					clusterConnectionMode = getConnectionOptions().isLoadBalanced()
							? ClusterConnectionMode.LOAD_BALANCED
							: clusterConnectionMode;

					t.mode(clusterConnectionMode);
					t.serverSelectionTimeout(getConnectionOptions().getServerSelectionTimeoutMS(),
							TimeUnit.MILLISECONDS);
					if (getConnectionOptions().getHosts() == null || getConnectionOptions().getHosts().size() == 0) {
						t.srvHost(getConnectionOptions().getHost());
					}

				}
			};
			clusterSettings.apply(ClusterSettings.builder());

			Block<ServerSettings.Builder> serverSettings = new Block<ServerSettings.Builder>() {

				@Override
				public void apply(com.mongodb.connection.ServerSettings.Builder t) {
					t.heartbeatFrequency(getConnectionOptions().getHeartbeatFrequencyMS(), TimeUnit.MILLISECONDS);

				}
			};
			serverSettings.apply(ServerSettings.builder());

			Block<SocketSettings.Builder> socketSettings = new Block<SocketSettings.Builder>() {

				@Override
				public void apply(com.mongodb.connection.SocketSettings.Builder t) {
					t.connectTimeout(getConnectionOptions().getConnectTimeoutMS(), TimeUnit.MILLISECONDS);
					t.readTimeout(getConnectionOptions().getReadTimeout(), TimeUnit.MILLISECONDS);

				}
			};
			serverSettings.apply(ServerSettings.builder());

			Block<SslSettings.Builder> sslSettings = new Block<SslSettings.Builder>() {

				@Override
				public void apply(com.mongodb.connection.SslSettings.Builder t) {
					t.enabled(tlsEnabled);
					t.invalidHostNameAllowed(getConnectionOptions().isSslInvalidHostNameAllowed());
					t.context(getConnectionOptions().getSslContext());

				}
			};

			MongoClientSettings.Builder mongoClientSettingBuilder = MongoClientSettings.builder()
					.compressorList(mongoCompressors).applyToConnectionPoolSettings(connectionPoolSettings)
					.applicationName(getConnectionOptions().getAppName()).applyToClusterSettings(clusterSettings)
					.applyToServerSettings(serverSettings).applyToSocketSettings(socketSettings)
					.applyToSslSettings(sslSettings)
					.readPreference(ReadPreference.valueOf(getConnectionOptions().getReadPreference()))
					.retryReads(getConnectionOptions().isRetryReads())
					.retryWrites(getConnectionOptions().isRetryWrites())
					.uuidRepresentation(UuidRepresentation.valueOf(getConnectionOptions().getUuidRepresentation()));

			if (getConnectionOptions().getUser() != null) {

				if (getConnectionOptions().getAuthenticationDb() == null) {
					getConnectionOptions().setAuthenticationDb(getConnectionOptions().getDatabase() == null ? "admin"
							: getConnectionOptions().getDatabase());
				}

				if (getConnectionOptions().getAuthSource() == null) {
					getConnectionOptions().setAuthSource(getConnectionOptions().getDatabase() == null ? "admin"
							: getConnectionOptions().getDatabase());
				}

				MongoCredential mongoCredential = null;

				switch (getConnectionOptions().getAuthMechanism()) {
				case GSSAPI:
					mongoCredential = MongoCredential.createGSSAPICredential(getConnectionOptions().getUser());
					break;
				case MONGODB_AWS:
					mongoCredential = MongoCredential.createAwsCredential(getConnectionOptions().getUser(),
							getConnectionOptions().getPassword().toCharArray());
					break;
				case MONGODB_X509:
					mongoCredential = MongoCredential.createMongoX509Credential(getConnectionOptions().getUser());
					break;
				case PLAIN:
					mongoCredential = MongoCredential.createPlainCredential(getConnectionOptions().getUser(),
							getConnectionOptions().getAuthenticationDb(),
							getConnectionOptions().getPassword().toCharArray());
					break;
				case SCRAM_SHA_1:
					mongoCredential = MongoCredential.createScramSha1Credential(getConnectionOptions().getUser(),
							getConnectionOptions().getAuthenticationDb(),
							getConnectionOptions().getPassword().toCharArray());
					break;
				case SCRAM_SHA_256:
					mongoCredential = MongoCredential.createScramSha256Credential(getConnectionOptions().getUser(),
							getConnectionOptions().getAuthenticationDb(),
							getConnectionOptions().getPassword().toCharArray());
					break;
				default:
					throw new IllegalArgumentException(
							"Unexpected value: " + getConnectionOptions().getAuthMechanism());

				}

				mongoClientSettingBuilder.credential(mongoCredential);
			}
			MongoClient mongoClient = MongoClients.create(mongoClientSettingBuilder.build());
			return mongoClient;

		} catch (Exception e) {
			e.printStackTrace();
			throw e;

		}

	}

	@Override
	public MongoDbConnectionOptions getConnectionOptions() {
		return (MongoDbConnectionOptions) super.getConnectionOptions();
	}

	@Override
	public MongoDbConnectionPool setConnectionOptions(NoSQLConnectionOptions connectionOptions) {
		return (MongoDbConnectionPool) super.setConnectionOptions(connectionOptions);
	}
}
