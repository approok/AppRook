/**
 * Factories for assembling application-specific data source providers. Choose the
 * connection type, supply matching options or a pool and observe the build outcome.
 * {@snippet :
 * import com.approok.core.Context;
 * import com.approok.provider.DataSourceProviderBuilder;
 * import com.approok.provider.core.sql.SQLConnectionPool;
 * import com.approok.provider.core.sql.types.ConnectionType;
 *
 * static void build(Context context, SQLConnectionPool mysqlPool) {
 *     DataSourceProviderBuilder.sqlProvider().setContext(context)
 *             .setConnectionType(ConnectionType.MySQL).setSqlConnectionPool(mysqlPool)
 *             .build(result -> {
 *                 if (result.failed()) System.err.println(result.cause());
 *                 else System.out.println(result.result().getDefaultColumnLetterCase());
 *             });
 * }
 * }
 */
package com.approok.provider;
