package com.approok.examples.async;

import java.util.concurrent.ExecutionException;

import com.approok.core.async.Future;
import com.approok.core.async.Futures;
import com.approok.core.async.Promise;
import com.approok.examples.support.ExampleSupport;

/** Combines AppRook futures for a primary quote, a fallback quote and final cleanup. */
public final class FutureCompositionExample {

    private FutureCompositionExample() {
    }

    /**
     * Checks the different completion conditions of {@code all}, {@code any} and {@code join}.
     * Manual completions keep the order reproducible without using timers.
     *
     * @param args unused command-line arguments
     * @throws Exception if a future has an unexpected outcome
     */
    public static void main(String[] args) throws Exception {
        var primary = Promise.<Integer>promise();
        var fallback = Promise.<Integer>promise();
        var primaryUnavailable = new IllegalStateException("Primary quote unavailable");

        var requireBoth = Futures.all(primary.future(), fallback.future());
        var firstQuote = Futures.any(primary.future(), fallback.future());
        var waitForBoth = Futures.join(primary.future(), fallback.future());

        primary.fail(primaryUnavailable);
        requireFailure(requireBoth, primaryUnavailable);
        if (settled(firstQuote) || settled(waitForBoth) || settled(fallback.future())) {
            throw new IllegalStateException("The fallback and its two compositions should still be pending");
        }
        System.out.println("all failed immediately; the fallback is still pending");

        fallback.complete(1500);
        if (!Integer.valueOf(1500).equals(ExampleSupport.await(firstQuote))) {
            throw new IllegalStateException("any did not return the fallback quote");
        }
        requireFailure(waitForBoth, primaryUnavailable);
        if (waitForBoth.causes().getFirst() != primaryUnavailable || waitForBoth.causes().getLast() != null) {
            throw new IllegalStateException("join did not report the failure at the primary input's position");
        }
        System.out.println("any returned 1500 cents; join observed both outcomes and reported the primary failure");
    }

    private static boolean settled(Future<?> future) {
        return future.succeeded() || future.failed();
    }

    private static void requireFailure(Future<?> future, Throwable expected) throws Exception {
        try {
            ExampleSupport.await(future);
        } catch (ExecutionException failure) {
            if (failure.getCause() == expected) {
                return;
            }
            throw failure;
        }
        throw new IllegalStateException("Expected the primary quote failure");
    }
}
