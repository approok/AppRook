/**
 * Oracle implementation of the shared JDBC provider contracts. Keep the pool
 * open while work is outstanding and close it when the application shuts down.
 * {@snippet :
 * import com.approok.core.Context;
 * import com.approok.provider.oracle.OracleConnectionOptions;
 * import com.approok.provider.oracle.OracleConnectionPool;
 *
 * static OracleConnectionPool configure(Context context, String host, int port) {
 *     var options = new OracleConnectionOptions().setHost(host).setPort(port);
 *     return new OracleConnectionPool(context, options, 4, false);
 * }
 * }
 */
package com.approok.provider.oracle;
