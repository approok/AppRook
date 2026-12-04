/**
 * SQL Server implementation of the shared JDBC provider contracts. Keep the pool
 * open while work is outstanding and close it when the application shuts down.
 * {@snippet :
 * import com.approok.core.Context;
 * import com.approok.provider.mssql.MsSQLConnectionOptions;
 * import com.approok.provider.mssql.MsSQLConnectionPool;
 *
 * static MsSQLConnectionPool configure(Context context, String host, int port) {
 *     var options = new MsSQLConnectionOptions().setHost(host).setPort(port);
 *     return new MsSQLConnectionPool(context, options, 4, false);
 * }
 * }
 */
package com.approok.provider.mssql;
