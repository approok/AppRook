/**
 * PostgreSQL implementation of the shared JDBC provider contracts. Keep the pool
 * open while work is outstanding and close it when the application shuts down.
 * {@snippet :
 * import com.approok.core.Context;
 * import com.approok.provider.postgresql.PgSQLConnectionOptions;
 * import com.approok.provider.postgresql.PgSQLConnectionPool;
 *
 * static PgSQLConnectionPool configure(Context context, String host, int port) {
 *     var options = new PgSQLConnectionOptions().setHost(host).setPort(port);
 *     return new PgSQLConnectionPool(context, options, 4, false);
 * }
 * }
 */
package com.approok.provider.postgresql;
