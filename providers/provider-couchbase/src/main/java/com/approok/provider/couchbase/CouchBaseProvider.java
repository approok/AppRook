package com.approok.provider.couchbase;

import com.couchbase.client.java.Bucket;
import com.couchbase.client.java.Cluster;
import com.couchbase.client.java.Collection;
import com.couchbase.client.java.manager.bucket.BucketSettings;
import com.approok.provider.core.nosql.NoSQLProvider;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;

/**
 * Exposes bucket and collection handles from the configured Couchbase cluster. Set the
 * pool first and keep the cluster connected throughout the lifetime of these handles.
 */
public class CouchBaseProvider extends NoSQLProvider<Cluster> {

	/** Creates a couch base provider with default field values. */
	public CouchBaseProvider() {
	}

	/**
	 * Requests disconnection of the shared SDK cluster through the pool.
	 * @param connection cluster handle acquired from this provider
	 */
	@Override
	public void releaseConnection(Cluster connection) {
		getConnectionPool().releaseConnection(connection);
	}

	/**
	 * Get the cluster
	 *
	 * @param handler callback that receives the cluster result or a reported failure
	 */
	@Override
	public void getConnection(Handler<AsyncResult<Cluster>> handler) {
		getConnectionPool().getConnection(handlerGetConnection -> {
			if (handlerGetConnection.succeeded()) {
				handler.handle(Future.succeededFuture(handlerGetConnection.result()));
			} else {
				handler.handle(Future.failedFuture(handlerGetConnection.cause()));
			}
		});

	}

	/**
	 * Obtains a bucket handle without creating a bucket.
	 * @param bucketName bucket to access
	 * @param handler receives the bucket handle on successful cluster acquisition
	 */
	public void getBucket(String bucketName, Handler<AsyncResult<Bucket>> handler) {
		getConnectionPool().getConnection(handlerGetconnection -> {
			if (handlerGetconnection.succeeded()) {
				handler.handle(Future.succeededFuture(handlerGetconnection.result().bucket(bucketName)));
			} else {
				handler.handle(Future.failedFuture(handlerGetconnection.cause()));
			}
		});
	}

	/**
	 * Creates a bucket with default settings and returns its SDK handle through the callback.
	 *
	 * @param bucketName name of the new bucket
	 * @param handler callback that receives the bucket or a reported creation failure
	 */
	public void createAndGetBucket(String bucketName, Handler<AsyncResult<Bucket>> handler) {
		getConnectionPool().getConnection(handlerGetconnection -> {
			if (handlerGetconnection.succeeded()) {
				try {
					BucketSettings bucketSettings = BucketSettings.create(bucketName);
					handlerGetconnection.result().buckets().createBucket(bucketSettings);
					handler.handle(Future.succeededFuture(handlerGetconnection.result().bucket(bucketName)));
				} catch (Exception e) {
					handler.handle(Future.failedFuture(e));
				}

			} else {
				handler.handle(Future.failedFuture(handlerGetconnection.cause()));
			}
		});
	}

	/**
	 * Creates a bucket with the supplied settings and returns its SDK handle through the callback.
	 *
	 * @param bucketSettings bucket settings used by Couchbase
	 * @param handler callback that receives the bucket or a reported creation failure
	 */
	public void createAndGetBucket(BucketSettings bucketSettings, Handler<AsyncResult<Bucket>> handler) {
		getConnectionPool().getConnection(handlerGetconnection -> {
			if (handlerGetconnection.succeeded()) {
				try {
					handlerGetconnection.result().buckets().createBucket(bucketSettings);
					handler.handle(Future.succeededFuture(handlerGetconnection.result().bucket(bucketSettings.name())));
				} catch (Exception e) {
					handler.handle(Future.failedFuture(e));
				}

			} else {
				handler.handle(Future.failedFuture(handlerGetconnection.cause()));
			}
		});
	}

	/**
	 * Obtains the default collection in the selected bucket.
	 * @param bucketName bucket name
	 * @param handler receives the collection or reported lookup failure
	 */
	public void getDefaultCollection(String bucketName, Handler<AsyncResult<Collection>> handler) {
		getConnectionPool().getConnection(handlerGetconnection -> {
			if (handlerGetconnection.succeeded()) {
				try {
					handler.handle(Future
							.succeededFuture(handlerGetconnection.result().bucket(bucketName).defaultCollection()));
				} catch (Exception e) {
					handler.handle(Future.failedFuture(e));
				}
			} else {
				handler.handle(Future.failedFuture(handlerGetconnection.cause()));
			}
		});
	}

	/**
	 * Obtains a collection through the bucket's default scope.
	 * @param bucketName bucket name
	 * @param collectionName collection name
	 * @param handler receives the collection or reported lookup failure
	 */
	public void getCollection(String bucketName, String collectionName, Handler<AsyncResult<Collection>> handler) {
		getConnectionPool().getConnection(handlerGetconnection -> {
			if (handlerGetconnection.succeeded()) {
				try {
					handler.handle(Future.succeededFuture(
							handlerGetconnection.result().bucket(bucketName).collection(collectionName)));
				} catch (Exception e) {
					handler.handle(Future.failedFuture(e));
				}

			} else {
				handler.handle(Future.failedFuture(handlerGetconnection.cause()));
			}
		});
	}

	@Override
	public CouchBaseConenctionPool getConnectionPool() {
		return (CouchBaseConenctionPool) super.getConnectionPool();
	}

}
