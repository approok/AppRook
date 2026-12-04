/**
 * MongoDB provider using a reusable Java driver client. Configure the options and
 * pool before requesting database or collection handles. Keep the shared client open
 * while those handles are active.
 * {@snippet :
 * import com.approok.provider.mongodb.MongoDbProvider;
 *
 * static void inspect(MongoDbProvider provider, String databaseName) {
 *     provider.getDatabase(databaseName, result -> {
 *         if (result.succeeded()) System.out.println(result.result().getName());
 *         else System.err.println(result.cause());
 *     });
 * }
 * }
 */
package com.approok.provider.mongodb;
