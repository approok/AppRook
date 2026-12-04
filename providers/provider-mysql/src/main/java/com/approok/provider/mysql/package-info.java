/**
 * MySQL implementation of the shared JDBC provider contracts. Keep the pool
 * open while work is outstanding and close it when the application shuts down.
 * {@snippet :
 * import com.approok.core.Context;
 * import com.approok.provider.mysql.MySQLConnectionOptions;
 * import com.approok.provider.mysql.MySQLConnectionPool;
 *
 * static MySQLConnectionPool configure(Context context, String host, int port) {
 *     var options = new MySQLConnectionOptions().setHost(host).setPort(port);
 *     return new MySQLConnectionPool(context, options, 4, false);
 * }
 * }
 */
package com.approok.provider.mysql;
