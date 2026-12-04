package com.approok.core.log;

import org.junit.jupiter.api.Test;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class LogCompletionTest {
    @Test void printedAndFilteredRecordsBothFinishSynchronously() {
        for (boolean allowed : new boolean[] {false, true}) {
            AtomicInteger prints = new AtomicInteger();
            ConsoleLogOutputProvider provider = new ConsoleLogOutputProvider() {
                @Override public boolean canBeWritten(Log log) { return allowed; }
                @Override public void printConsole(Log log) { prints.incrementAndGet(); }
            };
            var result = provider.writeLog(null);
            assertTrue(result.succeeded()); assertFalse(result.failed()); assertNull(result.cause());
            assertEquals(allowed ? 1 : 0, prints.get());
        }
    }

    @Test void printingFailureIsReturnedAsFailedFuture() {
        Throwable failure = new IllegalStateException("output failed");
        ConsoleLogOutputProvider provider = new ConsoleLogOutputProvider() {
            @Override public boolean canBeWritten(Log log) { return true; }
            @Override public void printConsole(Log log) { throw (IllegalStateException) failure; }
        };
        var result = assertDoesNotThrow(() -> provider.writeLog(null));
        assertTrue(result.failed()); assertSame(failure, result.cause());
    }
}
