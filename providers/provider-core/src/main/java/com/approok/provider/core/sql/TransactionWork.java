package com.approok.provider.core.sql;

import com.approok.core.async.Promise;

/**
 * Contains the work that runs inside a managed SQL transaction. Supply it as a lambda and settle
 * the promise after the last required SQL callback. Failing the promise requests a rollback.
 *
 * @param <T> work result type
 */
@FunctionalInterface
public interface TransactionWork<T> {
    /**
     * Starts the caller's work on the supplied transaction.
     * @param transaction exclusive transaction for dependent SQL operations
     * @param result promise used to report success or request rollback
     * @throws Exception if the work cannot be started
     */
    void run(SQLTransaction transaction, Promise<T> result) throws Exception;
}
