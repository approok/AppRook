package com.approok.provider.core.sql;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;

/** Shared daemon executors keep blocking JDBC calls away from context event loops. */
final class SQLExecutors {
    static final Executor JDBC = new ThreadPoolExecutor(4, 32, 60, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1024), runnable -> {
                Thread thread = new Thread(runnable, "wilabs-jdbc");
                thread.setDaemon(true);
                return thread;
            });
    static final ScheduledExecutorService TIMER = timer();
    static final Executor CONTROL = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "wilabs-jdbc-control");
        thread.setDaemon(true);
        return thread;
    });

    /** Prevents construction of this internal executor holder. */
    private SQLExecutors() { }

    /** Removes cancelled deadlines immediately rather than retaining completed transactions. */
    private static ScheduledExecutorService timer() {
        ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, "wilabs-jdbc-timer"); thread.setDaemon(true); return thread;
        });
        timer.setRemoveOnCancelPolicy(true); return timer;
    }

    /** Delivers a settled result once; a user exception cannot repeat database work. */
    static <T> void deliver(Handler<AsyncResult<T>> handler, AsyncResult<T> result) {
        try { handler.handle(result); }
        catch (Throwable error) { report(error); }
    }

    /** Reports callback and background cleanup errors without changing a database outcome. */
    static void report(Throwable error) {
        System.getLogger(SQLExecutors.class.getName()).log(System.Logger.Level.ERROR,
                "SQL callback or cleanup failed", error);
    }
}
