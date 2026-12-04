/**
 * YugabyteDB YSQL implementation of the shared JDBC provider contracts. Keep the pool
 * open while work is outstanding and close it when the application shuts down.
 * {@snippet :
 * import com.approok.core.Context;
 * import com.approok.provider.yugabytedb.YgSQLConnectionOptions;
 * import com.approok.provider.yugabytedb.YgSQLConnectionPool;
 *
 * static YgSQLConnectionPool configure(Context context, String host, int port) {
 *     var options = new YgSQLConnectionOptions().setHost(host).setPort(port);
 *     return new YgSQLConnectionPool(context, options, 4, false);
 * }
 * }
 */
package com.approok.provider.yugabytedb;
