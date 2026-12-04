/**
 * Integration fixtures for AppRook JDBC provider behavior. The live suites exercise
 * transaction ownership, rollback, cleanup and recovery with real databases. Use the
 * opt-in harness configuration when running against provisioned test servers.
 * {@snippet :
 * import com.approok.provider.core.sql.TransactionOptions;
 *
 * var options = new TransactionOptions()
 *         .setAcquireTimeoutMillis(5_000)
 *         .setStatementTimeoutMillis(2_000);
 * }
 */
package com.approok.provider.integration;
