package com.approok.core.async;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Observes input futures and starts their deferred producers after registration.
 * All three factories succeed immediately with null for zero inputs. Early completion
 * of an aggregate leaves the remaining inputs running. Inspect {@link #causes()} for
 * failure details by input position.
 */
public class Futures extends PromiseImpl<Object> {

    /** Creates a helper for combining futures. */
    public Futures() {
    }

    /** Determines when the aggregate settles as individual futures complete. */
    private enum Mode { JOIN, ALL, ANY }

    private Future<?>[] futures = new Future<?>[0];
    private Throwable[] failures = new Throwable[0];
    private boolean[] completed = new boolean[0];
    private int completedCount;
    private Throwable firstFailure;
    private boolean decided;

    /**
     * Waits for all inputs and fails if any failed.
     * @param futures inputs in diagnostic order
     * @return the aggregate future
     * @throws NullPointerException if the array or an element is null
     */
    public static Futures join(Future... futures) {
        return aggregate(Mode.JOIN, futures);
    }

    /**
     * Fails on the first observed failure, otherwise succeeds after all inputs succeed.
     * @param futures inputs in diagnostic order
     * @return the aggregate future
     * @throws NullPointerException if the array or an element is null
     */
    public static Futures all(Future... futures) {
        return aggregate(Mode.ALL, futures);
    }

    /**
     * Succeeds with the first observed success, otherwise fails once all inputs fail.
     * @param futures inputs in diagnostic order
     * @return the aggregate future
     * @throws NullPointerException if the array or an element is null
     */
    public static Futures any(Future... futures) {
        return aggregate(Mode.ANY, futures);
    }

    private static Futures aggregate(Mode mode, Future<?>[] inputs) {
        Objects.requireNonNull(inputs, "No null futures accepted");
        Futures aggregate = new Futures();
        aggregate.futures = inputs.clone();
        // Validate before registering callbacks or starting any deferred work.
        for (Future<?> input : aggregate.futures) Objects.requireNonNull(input, "No null future accepted");
        aggregate.failures = new Throwable[inputs.length];
        aggregate.completed = new boolean[inputs.length];
        if (inputs.length == 0) {
            aggregate.complete();
            return aggregate;
        }
        for (int i = 0; i < aggregate.futures.length; i++) {
            aggregate.observe(mode, i, aggregate.futures[i]);
        }
        // Already-settled futures and third-party Future implementations need no cast.
        for (Future<?> input : aggregate.futures) {
            if (input instanceof PromiseImpl<?> promise) promise.start();
        }
        return aggregate;
    }

    private <T> void observe(Mode mode, int index, Future<T> input) {
        input.addListener(new Listener<T>() {
            @Override public void onSuccess(T value) { accept(mode, index, value, null); }
            @Override public void onFailure(Throwable failure) {
                accept(mode, index, null, failure == null
                        ? new Throwable("Input future failed without a cause") : failure);
            }
        });
    }

    private void accept(Mode mode, int index, Object value, Throwable failure) {
        Throwable finalFailure;
        synchronized (this) {
            if (completed[index]) return;
            completed[index] = true;
            failures[index] = failure;
            if (firstFailure == null && failure != null) firstFailure = failure;
            completedCount++;

            // Bookkeeping and the terminal decision share a lock, so a racing
            // success cannot finish join before the final failure is recorded.
            if (decided) return;
            boolean finish = switch (mode) {
                case JOIN -> completedCount == futures.length;
                case ALL -> failure != null || completedCount == futures.length;
                case ANY -> failure == null || completedCount == futures.length;
            };
            if (!finish) return;
            decided = true;
            finalFailure = mode == Mode.ANY && failure == null ? null : firstFailure;
        }
        // Partial failures are private bookkeeping, never the public cause of a
        // pending (or successful any) result. Notify outside the aggregate lock.
        if (finalFailure == null) tryComplete(value);
        else tryFail(finalFailure);
    }

    @Override
    public Futures onFailure(Handler<Throwable> handler) {
        return (Futures) super.onFailure(handler);
    }

    @Override
    public Futures onSuccess(Handler<Object> handler) {
        return (Futures) super.onSuccess(handler);
    }

    /**
     * {@return an unmodifiable snapshot in input order, with null for pending and successful
     * inputs and a cause for each observed failure}
     */
    public synchronized List<Throwable> causes() {
        return Collections.unmodifiableList(Arrays.asList(failures.clone()));
    }

    /**
     * Records a diagnostic cause at each position containing the given future object.
     * The aggregate outcome stays fixed by its completion rules.
     * @param future input whose position to update
     * @param failure failure reason, possibly null
     */
    protected synchronized void addFailure(Future future, Throwable failure) {
        for (int i = 0; i < futures.length; i++) {
            if (future == futures[i]) failures[i] = failure;
        }
    }
}
