package com.approok.core.socket.spi;

import com.approok.core.Context;
import com.approok.core.app.AppRookConfig;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.message.TCPMessage;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.core.type.AsyncMessageStatus;
import com.approok.core.type.TcpMessageCode;
import io.netty.channel.ChannelFuture;
import io.netty.channel.DefaultChannelPromise;
import io.netty.util.ReferenceCountUtil;
import io.netty.util.concurrent.ImmediateEventExecutor;
import org.junit.jupiter.api.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

class CommunicationCompletionTest {
    Context context;
    CommunicationSpi spi;
    ClusterNode node;
    TCPMessageSocket socket;
    DefaultChannelPromise write;
    boolean throwOnWrite;

    @BeforeEach void setup() {
        AppRookConfig config = new AppRookConfig();
        config.setContextThreadCount(1); config.setWorkerThreadCount(1);
        context = new Context(config) {}; context.setId("local");
        spi = new CommunicationSpi(context, null, new CommunicationSpiConfig()) {
            @Override public Context getContext() { return context; }
        };
        socket = new TCPMessageSocket() {
            @Override public ChannelFuture writeAndFlush(Object message) {
                ReferenceCountUtil.release(message);
                if (throwOnWrite) throw new IllegalStateException("write failed");
                return write;
            }
        };
        write = new DefaultChannelPromise(socket, ImmediateEventExecutor.INSTANCE);
        node = new ClusterNode(); node.setId("remote"); node.setComSocket(socket);
    }

    @AfterEach void cleanup() {
        socket.unsafe().closeForcibly();
        context.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
        context.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
    }

    @Test void synchronousWriteFailureRemovesTimeoutAndCallsObserverOnceEvenWhenItThrows() {
        throwOnWrite = true;
        AtomicInteger calls = new AtomicInteger();
        assertDoesNotThrow(() -> spi.send(node, new TCPMessage(), 0, response -> {
            assertTrue(response.failed());
            calls.incrementAndGet();
            throw new IllegalStateException("observer failed");
        }));
        spi.expireRequests();
        assertTrue(spi.mRequestQueue.isEmpty());
        assertEquals(1, calls.get());
    }

    @Test void asyncWriteFailureWinsBeforeTimeoutOrLateResponse() {
        TCPMessage request = new TCPMessage();
        AtomicInteger calls = new AtomicInteger();
        Throwable failure = new IllegalStateException("flush failed");
        spi.send(node, request, 0, response -> {
            assertSame(failure, response.cause()); calls.incrementAndGet();
        });
        assertEquals(0, calls.get());
        write.setFailure(failure);
        spi.expireRequests(); reply(request);
        assertEquals(1, calls.get());
        assertTrue(spi.mRequestQueue.isEmpty());
    }

    @Test void responseTimeoutAndWriteFailureRaceHasOneWinner() throws Exception {
        ExecutorService workers = Executors.newFixedThreadPool(3);
        try {
            for (int iteration = 0; iteration < 40; iteration++) {
                write = new DefaultChannelPromise(socket, ImmediateEventExecutor.INSTANCE);
                DefaultChannelPromise pendingWrite = write;
                TCPMessage request = new TCPMessage();
                AtomicInteger calls = new AtomicInteger();
                spi.send(node, request, 1, response -> calls.incrementAndGet());
                spi.mRequestQueue.get(request.getId()).time = 0;
                CyclicBarrier barrier = new CyclicBarrier(3);
                java.util.List<Callable<Void>> contenders = java.util.List.of(
                    () -> { barrier.await(); spi.expireRequests(); return null; },
                    () -> { barrier.await(); reply(request); return null; },
                    () -> { barrier.await(); pendingWrite.tryFailure(new IllegalStateException("late write")); return null; });
                for (java.util.concurrent.Future<Void> task : workers.invokeAll(contenders)) task.get();
                assertEquals(1, calls.get());
                assertTrue(spi.mRequestQueue.isEmpty());
            }
        } finally { workers.shutdownNow(); }
    }

    @Test void duplicateRequestIdDoesNotReplaceOriginalOwner() {
        TCPMessage request = new TCPMessage();
        AtomicInteger original = new AtomicInteger();
        AtomicInteger duplicate = new AtomicInteger();
        spi.send(node, request, 100, reply -> { assertTrue(reply.succeeded()); original.incrementAndGet(); });
        spi.send(node, request.copy(), 100, reply -> { assertTrue(reply.failed()); duplicate.incrementAndGet(); });
        assertEquals(1, spi.mRequestQueue.size());
        reply(request);
        assertEquals(1, original.get()); assertEquals(1, duplicate.get());
    }

    @Test void cancellationSuppressesAllLateCompletions() {
        TCPMessage request = new TCPMessage();
        AtomicInteger calls = new AtomicInteger();
        spi.send(node, request, 0, response -> calls.incrementAndGet());
        spi.cancelRequest(request.getId());
        write.setFailure(new IllegalStateException("cancelled"));
        reply(request); spi.expireRequests();
        assertEquals(0, calls.get());
    }

    private void reply(TCPMessage request) {
        TCPMessage response = request.copy();
        response.setCode(TcpMessageCode.TCP_COM_RESPONSE).setStatus(AsyncMessageStatus.SUCCEEDED);
        spi.getMessageReceiveHandler().handle(response);
    }
}
