package com.approok.core;

import com.approok.core.async.Handler;

/**
 * A periodic check for {@link Context#retry(RetryTask, Handler, int, int)}.
 * Implement {@link #run()} for one attempt. Call {@link #complete(Object)} or
 * {@link #fail(Throwable)} to finish, or return without a signal to try again.
 * Create a separate task for each registration.
 * <p>
 * This class uses the {@link RetryTask} completion mechanism. Keep {@link WiRetry}
 * for code that overrides {@code onComplate}, accesses {@code mComplateHandler}
 * or requires a {@code WiRetry} parameter.
 *
 * @param <T> successful result type
 * @since 1.0.0
 */
public abstract class AppRookRetry<T> extends RetryTask<T> {

    /** Creates a check for one retry registration. */
    public AppRookRetry() {
    }
}
