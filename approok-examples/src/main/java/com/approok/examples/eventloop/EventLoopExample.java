package com.approok.examples.eventloop;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import com.approok.core.app.EventBusApplication;
import com.approok.examples.support.ExampleSupport;

/** Shows where context callbacks, worker tasks and timers execute. */
public final class EventLoopExample {

    private EventLoopExample() {
    }

    /**
     * Runs a worker task, posts its result to the context and verifies timer cancellation.
     *
     * @param args unused
     * @throws Exception if a callback times out or the runtime cannot start or stop
     */
    public static void main(String[] args) throws Exception {
        var app = new EventBusApplication("event-loop-example", ExampleSupport.appRookConfig());
        try {
            ExampleSupport.deploy(app);
            var contextThread = new CompletableFuture<String>();
            var work = new CompletableFuture<String>();
            var timer = new CompletableFuture<String>();

            app.runOnContext(ignored -> contextThread.complete(Thread.currentThread().getName()));
            app.runOnWorker(ignored -> {
                String worker = Thread.currentThread().getName();
                int total = 20 + 22;
                app.runOnContext(context -> work.complete(total + " on " + worker
                        + ", delivered on " + Thread.currentThread().getName()));
            });
            app.runOnContext(ignored -> {
                long discarded = app.timer(tick -> timer.completeExceptionally(
                        new IllegalStateException("Canceled timer was invoked")), 10);
                app.cancel(discarded);
                app.timer(tick -> timer.complete(Thread.currentThread().getName()), 25);
            });

            System.out.println("Context callback on " + contextThread.get(10, TimeUnit.SECONDS));
            System.out.println("Worker result: " + work.get(10, TimeUnit.SECONDS));
            System.out.println("Timer fired on " + timer.get(10, TimeUnit.SECONDS) + "; canceled timer stayed silent");
        } finally {
            ExampleSupport.shutdown(app);
        }
    }
}
