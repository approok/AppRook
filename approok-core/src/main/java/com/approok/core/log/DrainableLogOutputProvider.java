package com.approok.core.log;

import com.approok.core.async.Future;

/** A log output with buffered writes and resources owned by the application. */
public interface DrainableLogOutputProvider extends LogOutputProvider {
    /**
     * Stops accepting records, drains buffered writes and releases the output's resources.
     * Repeated calls observe the same outcome. The calling thread is free to continue.
     *
     * @return the drain outcome, including a delivery failure or timeout
     */
    Future<Void> closeAsync();
}
