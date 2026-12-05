package com.approok.stream.provider;

import com.approok.core.async.*;
import com.approok.core.buffer.Buffer;
import com.approok.core.json.JsonObject;
import com.approok.stream.chain.ChainLink;
import com.approok.stream.type.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class OutputCompletionTest {
    @TempDir Path directory;

    static class Target extends AbstractOutputTarget<Object> {
        Promise<Void> write = Promise.promise();
        Promise<Object> init = Promise.promise();
        Promise<Void> close = Promise.promise();
        boolean throwWrite;
        boolean throwClose;
        Target(String id) { super(id, "chain", false); setStatus(OutputTargetStatus.READY); }
        @Override public Future<Object> init() { return init; }
        @Override public Future<Void> write(ChainLink link) {
            if (throwWrite) throw new IllegalStateException("synchronous write failure");
            return write;
        }
        @Override public Future<Void> close() {
            if (throwClose) throw new IllegalStateException("synchronous close failure");
            return close;
        }
        @Override public Object getChannel() { return null; }
        @Override public OutputType getType() { return OutputType.FILE; }
    }

    static ChainLink link() {
        Buffer bytes = Buffer.buffer("payload");
        ChainLink link;
        try { link = new ChainLink(bytes); } finally { bytes.release(); }
        link.setChainInfo(new JsonObject().put("id", "chain").put("complated", false));
        return link;
    }

    @Test void writeWaitsForAllTargetsAndPropagatesFailureOnce() {
        OutputProviderImpl provider = new OutputProviderImpl(null, false);
        Target one = new Target("one"), two = new Target("two");
        provider.addOutputTarget(one); provider.addOutputTarget(two);
        provider.onExceptionCaught(error -> { throw new IllegalStateException("observer"); });
        Future<ChainLink> result = provider.write(link());
        AtomicInteger calls = new AtomicInteger(); result.onComplete(ignored -> calls.incrementAndGet());
        Throwable failure = new IllegalStateException("disk failed");
        one.write.fail(failure);
        assertFalse(result.isComplated());
        two.write.complete();
        assertFalse(one.write.tryComplete());
        assertTrue(result.failed()); assertSame(failure, result.cause()); assertEquals(1, calls.get());
    }

    @Test void successfulAndEmptyWritesSucceed() {
        OutputProviderImpl provider = new OutputProviderImpl(null, false);
        ChainLink link = link();
        assertSame(link, provider.write(link).result());
        Target one = new Target("one"); provider.addOutputTarget(one);
        Future<ChainLink> result = provider.write(link);
        assertFalse(result.isComplated());
        one.write.complete(); assertSame(link, result.result()); assertTrue(result.succeeded());
    }

    @Test void synchronousWriteAndCloseErrorsReturnFailedFutures() {
        OutputProviderImpl provider = new OutputProviderImpl(null, false);
        Target target = new Target("one"); provider.addOutputTarget(target);
        target.throwWrite = true; target.throwClose = true;
        assertTrue(assertDoesNotThrow(() -> provider.write(link())).failed());
        assertTrue(assertDoesNotThrow(() -> provider.close(link())).failed());
    }

    @Test void initFailureSettlesEvenWhenErrorObserverThrows() {
        OutputProviderImpl provider = new OutputProviderImpl(null, false);
        Target target = new Target("one"); target.setStatus(OutputTargetStatus.CREATED);
        provider.addOutputTarget(target);
        provider.onExceptionCaught(error -> { throw new IllegalStateException("observer"); });
        Future<Void> result = provider.initOutputs("chain");
        Throwable failure = new IllegalStateException("initialization failed");
        target.init.fail(failure);
        assertTrue(result.failed()); assertSame(failure, result.cause());
    }

    @Test void closeWaitsForTargetsAndPreservesFailure() {
        OutputProviderImpl provider = new OutputProviderImpl(null, false);
        Target one = new Target("one"), two = new Target("two");
        provider.addOutputTarget(one); provider.addOutputTarget(two);
        Future<Void> result = provider.close(link());
        Throwable failure = new IllegalStateException("close failed");
        one.close.fail(failure); assertFalse(result.isComplated());
        two.close.complete(); assertSame(failure, result.cause());
    }

    @Test void managedCloseDoesNotRepeatTargetCloseAfterProviderFailure() {
        var failure = new IllegalStateException("provider cleanup failed");
        var provider = new OutputProviderImpl(null, false) {
            @Override public Future<Void> close(ChainLink link) {
                Future<Void> targetClosed = super.close(link);
                return Future.future(done -> targetClosed.onComplete(closed -> {
                    if (closed.succeeded()) done.tryFail(failure);
                    else done.tryFail(closed.cause());
                }));
            }
        };
        var closes = new AtomicInteger();
        var target = new Target("target") {
            @Override public Future<Void> close() {
                if (closes.incrementAndGet() > 1)
                    return Future.failedFuture(new IllegalStateException("target closed twice"));
                return Future.succeededFuture();
            }
        };
        provider.addOutputTarget(target);

        var outcome = Futures.join(AbstractOutputProvider.closeTransfer(provider, target, link()));

        assertSame(failure, outcome.cause());
        assertEquals(0, failure.getSuppressed().length);
        assertEquals(1, closes.get());
    }

    @Test void managedCloseIsSharedThroughAnOutputProviderDelegate() {
        var delegate = new OutputProviderImpl(null, false);
        var closes = new AtomicInteger();
        var target = new Target("wrapped-target") {
            @Override public Future<Void> close() {
                if (closes.incrementAndGet() > 1)
                    return Future.failedFuture(new IllegalStateException("target closed twice"));
                return Future.succeededFuture();
            }
        };
        delegate.addOutputTarget(target);
        var wrapper = (OutputProvider) java.lang.reflect.Proxy.newProxyInstance(
                OutputProvider.class.getClassLoader(), new Class<?>[]{OutputProvider.class}, (proxy, method, args) -> {
                    try {
                        return method.invoke(delegate, args);
                    } catch (java.lang.reflect.InvocationTargetException failure) {
                        throw failure.getCause();
                    }
                });
        ChainLink link = link();

        var result = Futures.join(AbstractOutputProvider.closeTransfer(wrapper, target, link));

        assertTrue(result.succeeded());
        assertEquals(1, closes.get());
        assertNull(link.targetCleanup());
    }

    @Test void customProviderOwnsClosingAnOpaqueTarget() {
        var closes = new AtomicInteger();
        var target = new Target("custom-target") {
            @Override public Future<Void> close() {
                if (closes.incrementAndGet() > 1)
                    return Future.failedFuture(new IllegalStateException("target closed twice"));
                return Future.succeededFuture();
            }
        };
        var delegate = new OutputProviderImpl(null, false);
        delegate.addOutputTarget(target);
        var wrapper = (OutputProvider) java.lang.reflect.Proxy.newProxyInstance(
                OutputProvider.class.getClassLoader(), new Class<?>[]{OutputProvider.class}, (proxy, method, args) -> {
                    if (method.getName().equals("close")) return target.close();
                    try {
                        return method.invoke(delegate, args);
                    } catch (java.lang.reflect.InvocationTargetException failure) {
                        throw failure.getCause();
                    }
                });
        ChainLink link = link();

        var result = Futures.join(AbstractOutputProvider.closeTransfer(wrapper, target, link));

        assertTrue(result.succeeded());
        assertEquals(1, closes.get());
        assertNull(link.targetCleanup());
    }

    @Test void fileObserverExceptionDoesNotTurnSuccessfulWriteIntoFailure() throws Exception {
        Path path = directory.resolve("output.bin");
        FileOutputTarget target = new FileOutputTarget(path, "chain", false);
        assertTrue(Futures.join(target.init()).succeeded());
        AtomicInteger notifications = new AtomicInteger();
        target.onChainLinkTransferComplated(link -> {
            notifications.incrementAndGet(); throw new IllegalStateException("observer");
        });
        try {
            Future<Void> write = target.write(link()); Futures.join(write);
            assertTrue(write.succeeded()); assertNull(write.cause());
            assertEquals(OutputTargetStatus.READY, target.getStatus());
            assertEquals("payload", Files.readString(path)); assertEquals(1, notifications.get());
        } finally { Futures.join(target.close()); }
    }

    @Test void preparationFailureStopsBeforeWritingOrAcknowledgingSuccess() {
        OutputProviderImpl provider = new OutputProviderImpl(null, false);
        provider.setCipher(new com.approok.security.Cipher());
        AtomicInteger writes = new AtomicInteger();
        FileOutputTarget target = new FileOutputTarget(directory.resolve("unused"), "chain", false) {
            @Override public Future<Void> write(ChainLink link) { writes.incrementAndGet(); return Future.succeededFuture(); }
        };
        target.setStatus(OutputTargetStatus.READY); provider.addOutputTarget(target);
        ChainLink link = link(); link.getChainInfo().put("data", new JsonObject());
        Future<ChainLink> result = assertDoesNotThrow(() -> provider.write(link));
        assertTrue(result.failed()); assertNotNull(result.cause()); assertEquals(0, writes.get());
    }
}
