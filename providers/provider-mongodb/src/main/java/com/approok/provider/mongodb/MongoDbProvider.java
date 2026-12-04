package com.approok.provider.mongodb;

import org.bson.Document;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.CreateCollectionOptions;
import com.approok.provider.core.nosql.NoSQLProvider;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;

/**
 * Supplies database and collection handles using the configured MongoDB pool. A handle
 * represents a driver namespace and can be returned before the server creates any data.
 */
public class MongoDbProvider extends NoSQLProvider<MongoClient> {

	/** Creates a mongo db provider with default field values. */
	public MongoDbProvider() {
	}

	/** Mongo db connection pool. */
	protected MongoDbConnectionPool mMongoDbConnectionPool;

	/**
	 * Get a available connection in the connection pool
	 *
	 * @param handler callback that receives the mongo client result or a reported failure
	 */
	@Override
	public void getConnection(Handler<AsyncResult<MongoClient>> handler) {
		getConnectionPool().getConnection(handlerGetConnection -> {
			if (handlerGetConnection.succeeded()) {
				handler.handle(Future.succeededFuture(handlerGetConnection.result()));
			} else {
				handler.handle(Future.failedFuture(handlerGetConnection.cause()));
			}
		});

	}

	/**
	 * Obtains the driver handle for a database.
	 * @param databaseName requested database name
	 * @param handler receives the handle or connection failure
	 */
	public void getDatabase(String databaseName, Handler<AsyncResult<MongoDatabase>> handler) {

		getConnectionPool().getConnection(handlerConnection -> {
			if (handlerConnection.succeeded()) {

				handler.handle(Future.succeededFuture(handlerConnection.result().getDatabase(databaseName)));

			} else {
				handler.handle(Future.failedFuture(handlerConnection.cause()));
			}
		});

	}

	/**
	 * Create and get MongoCollection by the given collectionName
	 *
	 * if database doesn't exists, The provider will create it.
	 *
	 * @param collectionName collection name for this operation
	 * @param collectionOptions {@link CreateCollectionOptions}
	 * @param handler callback that receives the result or a reported failure
	 * @param databaseName database name
	 */
	public void createCollection(String databaseName, String collectionName, CreateCollectionOptions collectionOptions,
			Handler<AsyncResult<MongoCollection<Document>>> handler) {

		getConnectionPool().getConnection(handlerConnection -> {
			if (handlerConnection.succeeded()) {

				// Create Collection
				handlerConnection.result().getDatabase(databaseName).createCollection(collectionName,
						collectionOptions);
				handler.handle(Future.succeededFuture(
						handlerConnection.result().getDatabase(databaseName).getCollection(collectionName)));

			} else {
				handler.handle(Future.failedFuture(handlerConnection.cause()));
			}
		});

	}

	/**
	 * Create and get MongoCollection by the given collectionName
	 *
	 * if database doesn't exists, The provider will create it.
	 *
	 * @param collectionName collection name for this operation
	 * @param handler callback that receives the result or a reported failure
	 * @param databaseName database name
	 */
	public void createCollection(String databaseName, String collectionName,
			Handler<AsyncResult<MongoCollection<Document>>> handler) {

		getConnectionPool().getConnection(handlerConnection -> {
			if (handlerConnection.succeeded()) {

				// Create Collection
				handlerConnection.result().getDatabase(databaseName).createCollection(collectionName);
				handler.handle(Future.succeededFuture(
						handlerConnection.result().getDatabase(databaseName).getCollection(collectionName)));

			} else {
				handler.handle(Future.failedFuture(handlerConnection.cause()));
			}
		});

	}

	/**
	 * Obtains a collection handle from the named database.
	 * @param databaseName requested database name
	 * @param collectionName requested collection name
	 * @param handler receives the handle or connection failure
	 */
	public void getCollection(String databaseName, String collectionName,
			Handler<AsyncResult<MongoCollection<Document>>> handler) {

		getConnectionPool().getConnection(handlerConnection -> {
			if (handlerConnection.succeeded()) {

				MongoDatabase database = handlerConnection.result().getDatabase(databaseName);
				
				MongoCollection<Document> collection = database.getCollection(collectionName);
				handler.handle(Future.succeededFuture(collection));

			} else {
				handler.handle(Future.failedFuture(handlerConnection.cause()));
			}
		});

	}

	/**
	 * Delegates to the MongoDB pool, which keeps the shared client open.
	 * @param connection handle acquired from this provider
	 */
	@Override
	public void releaseConnection(MongoClient connection) {
		getConnectionPool().releaseConnection(connection);
	}

	@Override
	public MongoDbConnectionPool getConnectionPool() {
		return (MongoDbConnectionPool) super.getConnectionPool();
	}

}
