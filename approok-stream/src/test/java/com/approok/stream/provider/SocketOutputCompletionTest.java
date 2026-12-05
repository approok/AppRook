package com.approok.stream.provider;

import com.approok.core.Context;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.*;
import com.approok.core.message.TCPMessage;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.tcp.NetworkClientConfig;
import com.approok.core.telemetry.StreamTransferDiagnostics;
import com.approok.core.telemetry.StreamTransferDiagnostics.Outcome;
import com.approok.stream.socket.ChainLinkSocket;
import com.approok.stream.type.OutputTargetStatus;
import com.approok.stream.type.StreamTCPMessageCode;
import io.netty.channel.*;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.ReferenceCountUtil;
import io.netty.util.concurrent.ImmediateEventExecutor;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class SocketOutputCompletionTest {
    Context context;
    EmbeddedChannel scheduler;
    TestSocket socket;
    SocketOutputTarget target;
    DefaultChannelPromise write;
    Handler<Void> timeout;
    Set<Long> cancelled = new HashSet<>();
    AtomicInteger failures = new AtomicInteger();
    AtomicInteger timerIds = new AtomicInteger();

    class TestSocket extends ChainLinkSocket {
        @Override public EventLoop eventLoop() { return scheduler.eventLoop(); }
        @Override public ChannelFuture writeAndFlush(Object frame) { ReferenceCountUtil.release(frame); return write; }
        @Override public ChannelFuture close() { return new DefaultChannelPromise(this, ImmediateEventExecutor.INSTANCE).setSuccess(); }
        void receive(com.approok.core.message.TCPMessage message) {
            var bytes = message.serialize();
            try { processEof(Set.of(bytes)); }
            finally { bytes.release(); }
        }
    }

    @BeforeEach void setup() {
        AppRookConfig config = new AppRookConfig();
        config.setContextThreadCount(1); config.setWorkerThreadCount(1);
        context = new Context(config) {
            @Override public long timer(Handler<Void> action, EventLoopGroup loop, long delay) { timeout = action; return timerIds.incrementAndGet(); }
            @Override public void cancel(long id) { cancelled.add(id); }
        };
        scheduler = new EmbeddedChannel();
        socket = new TestSocket();
        socket.setContext(context);
        write = new DefaultChannelPromise(socket, ImmediateEventExecutor.INSTANCE);
        target = new SocketOutputTarget(context, "chain", SocketAddress.inetSocketAddress(1, "127.0.0.1"), new NetworkClientConfig(), false);
        target.setChannel(socket); target.setStatus(OutputTargetStatus.READY);
        socket.mSocketOutputTarget = target;
        target.onTransferException(error -> { failures.incrementAndGet(); throw new IllegalStateException("observer"); });
    }

    @AfterEach void cleanup() {
        socket.unsafe().closeForcibly(); scheduler.finishAndReleaseAll();
        context.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
        context.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
    }

    @Test void timeoutFailsPendingWriteAndLateWriteCannotCompleteAgain() {
        Future<Void> result = target.write(OutputCompletionTest.link()); Futures.join(result);
        assertFalse(result.isComplated());
        timeout.handle(null);
        Throwable failure = result.cause(); assertTrue(result.failed());
        assertDoesNotThrow(() -> write.setSuccess());
        assertDoesNotThrow(() -> timeout.handle(null));
        assertSame(failure, result.cause()); assertEquals(1, failures.get());
        assertEquals(OutputTargetStatus.FAILED, target.getStatus()); assertTrue(cancelled.contains(1L));
    }

    @Test void writeFailureCancelsTimerAndObserverFailureCannotLeavePromisePending() {
        Future<Void> result = target.write(OutputCompletionTest.link()); Futures.join(result);
        Throwable failure = new IllegalStateException("write failed");
        write.setFailure(failure); timeout.handle(null);
        assertTrue(result.failed()); assertSame(failure, result.cause()); assertEquals(1, failures.get());
        assertTrue(cancelled.contains(1L));
    }

    @Test void remoteTransferErrorSettlesPendingWriteWithOriginalCause() {
        Future<Void> result = target.write(OutputCompletionTest.link()); Futures.join(result);
        Throwable failure = new IllegalStateException("remote target failed");
        socket.onTransferFailure().handle(failure);
        write.setSuccess(); timeout.handle(null);
        assertSame(failure, result.cause()); assertTrue(result.failed()); assertEquals(1, failures.get());
    }

    @Test void flushedWriteRemainsSuccessfulWhileMissingAckReportsTransferFailureOnce() {
        Future<Void> result = target.write(OutputCompletionTest.link()); Futures.join(result);
        write.setSuccess(); assertTrue(result.succeeded());
        timeout.handle(null); timeout.handle(null);
        assertTrue(result.succeeded()); assertNull(result.cause()); assertEquals(1, failures.get());
    }

    @Test void staleAckTimeoutAndWriteCallbackCannotAffectNextLink() {
        var first = OutputCompletionTest.link(); first.getChainInfo().put("position", 7L);
        Future<Void> firstResult = target.write(first); Futures.join(firstResult);
        Handler<Void> oldTimeout = timeout;
        DefaultChannelPromise oldWrite = write;
        var ack = new com.approok.core.message.TCPMessage().setPayload(first.getChainInfo().toBuffer());
        assertTrue(target.acknowledgeTransfer(ack));
        assertTrue(firstResult.succeeded());

        var second = OutputCompletionTest.link(); second.getChainInfo().put("position", 14L);
        write = new DefaultChannelPromise(socket, ImmediateEventExecutor.INSTANCE);
        Future<Void> secondResult = target.write(second); Futures.join(secondResult);
        assertFalse(target.acknowledgeTransfer(ack));
        oldTimeout.handle(null); oldWrite.setFailure(new IllegalStateException("late write callback"));
        assertFalse(secondResult.isComplated()); assertEquals(0, failures.get());
        assertFalse(cancelled.contains(2L));
        assertEquals(OutputTargetStatus.READY, target.getStatus());
        write.setSuccess();
        assertTrue(target.acknowledgeTransfer(new com.approok.core.message.TCPMessage().setPayload(second.getChainInfo().toBuffer())));
        assertTrue(secondResult.succeeded()); assertTrue(cancelled.contains(2L));
    }

    @Test void overlappingWriteIsRejectedWithoutReplacingActiveTransfer() {
        var first = OutputCompletionTest.link();
        Future<Void> pending = target.write(first); Futures.join(pending);
        Future<Void> overlapping = target.write(OutputCompletionTest.link()); Futures.join(overlapping);
        assertTrue(overlapping.failed()); assertFalse(pending.isComplated());
        assertEquals(0, failures.get()); assertEquals(1, timerIds.get());
        assertTrue(target.acknowledgeTransfer(new com.approok.core.message.TCPMessage().setPayload(first.getChainInfo().toBuffer())));
        assertTrue(pending.succeeded());
    }

    @Test void closingFailsPendingWriteOnceAndCancelsItsTimer() {
        Future<Void> pending = target.write(OutputCompletionTest.link()); Futures.join(pending);
        Future<Void> closing = target.close(); Futures.join(closing);
        Throwable failure = pending.cause();
        assertNotNull(failure); assertTrue(closing.succeeded());
        write.setSuccess(); timeout.handle(null);
        assertSame(failure, pending.cause()); assertEquals(1, failures.get());
        assertTrue(cancelled.contains(1L));
    }

    @Test void ackMatchesSubmittedMetadataAfterTheCallerMutatesItsLink() {
        var link = OutputCompletionTest.link();
        link.getChainInfo().put("position", 7L);
        var ack = new com.approok.core.message.TCPMessage().setPayload(link.getChainInfo().toBuffer());
        Future<Void> result = target.write(link);
        Futures.join(result);
        write.setSuccess();
        link.getChainInfo().put("id", "observer-changed");
        link.getChainInfo().put("position", 25L);

        assertTrue(target.acknowledgeTransfer(ack));
        assertTrue(result.succeeded());
        assertTrue(cancelled.contains(1L));
    }

    @Test void duplicateAckDoesNotReachChainOrCancelNextLinksTimer() {
        AtomicInteger chainReplies = new AtomicInteger();
        socket.setChain((com.approok.stream.chain.Chain) java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {com.approok.stream.chain.Chain.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("linkMessageReceived"))
                        return (Handler<com.approok.core.message.TCPMessage>) message -> chainReplies.incrementAndGet();
                    throw new UnsupportedOperationException(method.getName());
                }));
        var first = OutputCompletionTest.link(); first.getChainInfo().put("position", 7L);
        Futures.join(target.write(first));
        var ack = new com.approok.core.message.TCPMessage().setPayload(first.getChainInfo().toBuffer())
                .setCode(com.approok.stream.type.StreamTCPMessageCode.STREAM_CHAIN_LINK_TRANSFER_COMPLATE);
        socket.receive((com.approok.core.message.TCPMessage) ack);
        assertEquals(1, chainReplies.get());
        write = new DefaultChannelPromise(socket, ImmediateEventExecutor.INSTANCE);
        var second = OutputCompletionTest.link(); second.getChainInfo().put("position", 14L);
        Future<Void> secondResult = target.write(second); Futures.join(secondResult);
        socket.receive((com.approok.core.message.TCPMessage) ack);
        assertEquals(1, chainReplies.get()); assertFalse(cancelled.contains(2L));
        assertFalse(secondResult.isComplated());
    }

    @Test void managementRecordsBoundedMatchedAcksAndFailuresSeparatelyFromFlush() {
        var before = StreamTransferDiagnostics.snapshot();
        for (int i = 1; i <= 17; i++) {
            var link = OutputCompletionTest.link();
            link.getChainInfo().put("position", 100L * i);
            write = new DefaultChannelPromise(socket, ImmediateEventExecutor.INSTANCE);
            Futures.join(target.write(link));
            write.setSuccess();
            assertEquals(before.pendingLinks() + 1, StreamTransferDiagnostics.snapshot().pendingLinks());
            var body = link.getChainInfo().toBuffer();
            try {
                var ack = new TCPMessage(body).setCode(i == 17 ? StreamTCPMessageCode.STREAM_CHAIN_TRANSFER_COMPLATE
                        : StreamTCPMessageCode.STREAM_CHAIN_LINK_TRANSFER_COMPLATE);
                assertTrue(target.acknowledgeTransfer(ack));
                assertFalse(target.acknowledgeTransfer(ack));
            } finally {
                body.release();
            }
        }
        write = new DefaultChannelPromise(socket, ImmediateEventExecutor.INSTANCE);
        Futures.join(target.write(OutputCompletionTest.link()));
        timeout.handle(null);
        timeout.handle(null);
        var after = StreamTransferDiagnostics.snapshot();
        assertEquals(before.startedLinks() + 18, after.startedLinks());
        assertEquals(before.pendingLinks(), after.pendingLinks());
        assertEquals(before.acknowledgedLinks() + 17, after.acknowledgedLinks());
        assertEquals(before.failedLinks() + 1, after.failedLinks());
        assertEquals(before.finalAcknowledgements() + 1, after.finalAcknowledgements());
        assertEquals(16, after.recent().size());
        assertEquals(Outcome.FAILED, after.recent().getFirst().outcome());
        assertNull(after.recent().getFirst().position());
        assertEquals(Outcome.FINAL_ACK, after.recent().get(1).outcome());
        assertEquals(1700L, after.recent().get(1).position());
        assertEquals(Outcome.ACKNOWLEDGED, after.recent().getLast().outcome());
        assertEquals(before.startedLinks() + 3, after.recent().getLast().sequence());
    }
}
