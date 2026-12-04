/**
 * Couchbase cluster, bucket and collection access. Configure the SDK environment and
 * credentials before acquiring a cluster. Releasing the cluster through the pool disconnects
 * it, so do so after dependent handles are finished.
 * {@snippet :
 * import com.approok.provider.couchbase.CouchBaseProvider;
 *
 * static void inspect(CouchBaseProvider provider, String bucket) {
 *     provider.getBucket(bucket, result -> {
 *         if (result.succeeded()) System.out.println(result.result().name());
 *         else System.err.println(result.cause());
 *     });
 * }
 * }
 */
package com.approok.provider.couchbase;
