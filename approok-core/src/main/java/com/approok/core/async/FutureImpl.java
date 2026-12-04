package com.approok.core.async;

import com.approok.core.Context;
import com.approok.core.async.Listener.Listeners;

import java.util.Objects;

/**
 * Publishes a single outcome under synchronization and notifies listeners outside the lock.
 * A listener added after completion receives the result during registration. Callback
 * runtime exceptions are logged and do not reverse the published outcome.
 * @param <T> success value type
 */
public class FutureImpl<T> implements Future<T> {

    /** Creates a pending future. */
    public FutureImpl() {
    }

    // A null completion is pending. Publish the result and cause together, once.
    /**
     * The result and failure published together when a future reaches its terminal state.
     *
     * @param <T> the value type
     */
    private record Completion<T>(T result, Throwable cause) { }
    private volatile Completion<T> completion;
    private Listener<T> listener;

    @Override
    public boolean succeeded() {
        Completion<T> current = completion;
        return current != null && current.cause() == null;
    }

    @Override
    public boolean failed() {
        Completion<T> current = completion;
        return current != null && current.cause() != null;
    }

    @Override
    public T result() {
        Completion<T> current = completion;
        return current == null ? null : current.result();
    }

    @Override
    public Throwable cause() {
        Completion<T> current = completion;
        return current == null ? null : current.cause();
    }

    @Override
    public Future<T> onComplete(Handler<AsyncResult<T>> handler) {
        Objects.requireNonNull(handler, "No null handler accepted");
        addListener(new Listener<T>() {
            @Override public void onSuccess(T value) { handler.handle(FutureImpl.this); }
            @Override public void onFailure(Throwable failure) { handler.handle(FutureImpl.this); }
        });
        return this;
    }

    @Override
    public Future<T> onSuccess(Handler<T> handler) {
        Objects.requireNonNull(handler, "No null handler accepted");
        addListener(new Listener<T>() {
            @Override public void onSuccess(T value) { handler.handle(value); }
            @Override public void onFailure(Throwable failure) { }
        });
        return this;
    }

    @Override
    public Future<T> onFailure(Handler<Throwable> handler) {
        Objects.requireNonNull(handler, "No null handler accepted");
        addListener(new Listener<T>() {
            @Override public void onSuccess(T value) { }
            @Override public void onFailure(Throwable failure) { handler.handle(failure); }
        });
        return this;
    }

    @Override
    public void addListener(Listener<T> listener) {
        Objects.requireNonNull(listener, "No null listener accepted");
        Completion<T> current;
        synchronized (this) {
            current = completion;
            if (current == null) {
                if (this.listener == null) {
                    this.listener = listener;
                } else {
                    Listeners<T> listeners;
                    if (this.listener instanceof Listeners<T> existing) {
                        listeners = existing;
                    } else {
                        listeners = new Listeners<>();
                        listeners.add(this.listener);
                        this.listener = listeners;
                    }
                    listeners.add(listener);
                }
                return;
            }
        }
        notifyListener(listener, current);
    }

    @Override
    public boolean tryComplete(T result) {
        return settle(new Completion<>(result, null));
    }

    /**
     * Publishes the failure if pending, substituting a descriptive cause when null.
     * @param cause failure reason
     * @return true if this call settled the future
     */
    public boolean tryFail(Throwable cause) {
        return settle(new Completion<>(null, cause == null
                ? new Throwable("Operation failed without a cause") : cause));
    }

    private boolean settle(Completion<T> outcome) {
        Listener<T> toNotify;
        synchronized (this) {
            if (completion != null) return false;
            completion = outcome;
            toNotify = listener;
            listener = null;
        }
        // User callbacks must observe a settled outcome and run outside the lock.
        if (toNotify != null) notifyListener(toNotify, outcome);
        return true;
    }

    private void notifyListener(Listener<T> listener, Completion<T> outcome) {
        try {
            if (outcome.cause() == null) listener.onSuccess(outcome.result());
            else listener.onFailure(outcome.cause());
        } catch (RuntimeException error) {
            System.getLogger(FutureImpl.class.getName()).log(System.Logger.Level.ERROR,
                    "Future listener failed", error);
        }
    }

    @Override
    public void tryCompleteOnContext(Context context) {
        // Plain futures have no deferred handler to execute.
    }

    @Override
    public boolean isComplated() {
        return completion != null;
    }

    @Override
    public boolean isFailed() {
        return failed();
    }

    /**
     * Transitions a pending future to failure when passed true.
     * @param failed true to publish failure, false to retain a pending or successful result
     * @throws IllegalStateException if the requested state conflicts with the published outcome
     * @deprecated use {@link #tryFail(Throwable)} to publish a specific failure
     */
    @Deprecated
    public void setFailed(boolean failed) {
        if (failed) {
            if (!tryFail(null) && !failed()) {
                throw new IllegalStateException("Result is already successful");
            }
        } else if (failed()) {
            throw new IllegalStateException("A failed result cannot be reset");
        }
    }
}
