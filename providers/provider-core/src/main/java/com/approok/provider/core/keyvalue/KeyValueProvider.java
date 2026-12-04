package com.approok.provider.core.keyvalue;

import java.time.Duration;
import java.util.Optional;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.provider.core.DataSourceProvider;

/**
 * Reads and writes expiring UTF-8 strings. Implement it for a different backend and use the same
 * callbacks for success, missing keys, and errors. Be prepared for an immediate callback if work
 * cannot be admitted.
 */
public interface KeyValueProvider extends DataSourceProvider {

    /**
     * Gets a value. A missing or expired key returns an empty Optional.
     *
     * @param key the string key to look up
     * @param handler the callback to invoke for this operation
     */
    void get(String key, Handler<AsyncResult<Optional<String>>> handler);

    /**
     * Creates or replaces a value and sets its expiry in the same operation.
     *
     * @param key the string key to set
     * @param value the value to write
     * @param ttl the duration for which the stored value should remain valid
     * @param handler the callback to invoke for this operation
     */
    void put(String key, String value, Duration ttl, Handler<AsyncResult<Void>> handler);

    /**
     * Atomically writes an expiring value when the key is absent. Returns true if written.
     *
     * @param key the string key to create if it is missing
     * @param value the value to write
     * @param ttl the duration for which the stored value should remain valid
     * @param handler the callback to invoke for this operation
     */
    void putIfAbsent(String key, String value, Duration ttl, Handler<AsyncResult<Boolean>> handler);

    /**
     * Rejects new operations and acknowledges closure once owned resources have stopped.
     *
     * @param handler the callback to invoke for this operation
     */
    void close(Handler<AsyncResult<Void>> handler);
}
