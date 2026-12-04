/**
 * JDBC configuration, pools, positional parameters, detached rows and transactions.
 * Use a standalone operation for one query. Use a managed transaction when several
 * operations must share a connection and commit or roll back together.
 * {@snippet :
 * import com.approok.provider.core.sql.QueryParameter;
 * import com.approok.provider.core.sql.SQLProvider;
 *
 * static void findOrder(SQLProvider provider, long id) {
 *     provider.executeQuery("select status from orders where id = ?",
 *             QueryParameter.create().addLong(id), outcome -> {
 *                 if (outcome.succeeded()) System.out.println(outcome.result().toJsonArray());
 *                 else System.err.println(outcome.cause());
 *             });
 * }
 * }
 */
package com.approok.provider.core.sql;
