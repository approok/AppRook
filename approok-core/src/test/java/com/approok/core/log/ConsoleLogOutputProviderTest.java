package com.approok.core.log;

import static org.junit.jupiter.api.Assertions.*;

import java.io.OutputStream;
import java.io.PrintStream;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import com.approok.core.async.AsyncResult;
import com.approok.core.type.LogLevel;
import io.netty.channel.nio.NioEventLoopGroup;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

@ResourceLock(Resources.SYSTEM_OUT)
class ConsoleLogOutputProviderTest {
    @Test void consoleSubclassStillReceivesItsPrintOverride() throws Exception {
        var call = new AtomicReference<Thread>();
        var record = new Log(LogLevel.INFO, "custom console");
        var provider = new ConsoleLogOutputProvider() {
            @Override public void printConsole(Log log) {
                if (log == record) call.set(Thread.currentThread());
            }
        };
        provider.config(new ConsoleLogOutputConfig());
        assertTrue(provider.writeLog(record).succeeded());
        assertSame(Thread.currentThread(), call.get());

        call.set(null);
        var loop = new NioEventLoopGroup(1);
        try {
            var written = new CompletableFuture<AsyncResult<Void>>();
            loop.execute(() -> provider.writeLog(record).onComplete(written::complete));
            assertTrue(written.get(2, TimeUnit.SECONDS).succeeded());
            assertNotNull(call.get());
            assertFalse(loop.next().inEventLoop(call.get()));
        } finally {
            loop.shutdownGracefully(0, 1, TimeUnit.SECONDS).get(3, TimeUnit.SECONDS);
        }
    }

    @Test void blockedConsoleDoesNotHoldTheEventLoop() throws Exception {
        var printed = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var completed = new CompletableFuture<AsyncResult<Void>>();
        var loop = new NioEventLoopGroup(1);
        var printedOnLoop = new AtomicBoolean();
        PrintStream original = System.out;
        try (var sink = new PrintStream(OutputStream.nullOutputStream()) {
            @Override public void println(String line) {
                if (!line.contains("console audit")) return;
                printedOnLoop.set(loop.next().inEventLoop());
                printed.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }) {
            System.setOut(sink);
            var provider = ConsoleLogOutputProvider.defaultConsoleLogOutputProvider();
            try {
                loop.execute(() -> provider.writeLog(new Log(LogLevel.INFO, "console audit"))
                        .onComplete(completed::complete));
                assertTrue(printed.await(2, TimeUnit.SECONDS));
                assertEquals(7, loop.submit(() -> 7).get(2, TimeUnit.SECONDS));
                assertFalse(printedOnLoop.get());
                assertFalse(completed.isDone());
            } finally {
                release.countDown();
            }
            assertTrue(completed.get(2, TimeUnit.SECONDS).succeeded());
        } finally {
            System.setOut(original);
            loop.shutdownGracefully(0, 1, TimeUnit.SECONDS).get(3, TimeUnit.SECONDS);
        }
    }
}
