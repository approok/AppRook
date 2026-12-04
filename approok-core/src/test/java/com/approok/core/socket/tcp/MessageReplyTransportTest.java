package com.approok.core.socket.tcp;

import com.approok.cache.CacheMessage;
import com.approok.cache.CacheMessageHandler;
import com.approok.cache.Caching;
import com.approok.core.Context;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;
import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.InteracMessageException;
import com.approok.core.message.TCPMessage;
import com.approok.core.socket.spi.CommunicationSpi;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.type.AsyncMessageStatus;
import com.approok.core.type.TcpMessageCode;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class MessageReplyTransportTest {
    private Context context;
    private TCPMessageSocket inbound;
    private TCPMessageSocket outbound;
    private final List<AbstractInteractMessage> received = new ArrayList<>();
    private CacheMessageHandler cacheHandler;

    @BeforeEach void setup() {
        AppRookConfig config = new AppRookConfig();
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        context = new Context(config) {
            private final Caching testCaching = new Caching(this) {
                @Override public CacheMessageHandler getCacheMessageHandler() { return cacheHandler; }
            };
            @Override public Caching caching() { return testCaching; }
        };
        context.setName("reply-test");
        context.setId("reply-node");
        inbound = new TCPMessageSocket();
        inbound.handler(received::add);
        outbound = new TCPMessageSocket() {
            @Override public ChannelFuture writeAndFlush(Object message) {
                ByteBuf bytes = (ByteBuf) message;
                try {
                    byte[] frame = new byte[bytes.readableBytes()];
                    bytes.getBytes(bytes.readerIndex(), frame);
                    // Exercise the production framer, split inside the terminator.
                    feed(Arrays.copyOfRange(frame, 0, frame.length - 2));
                    feed(Arrays.copyOfRange(frame, frame.length - 2, frame.length));
                    return newSucceededFuture();
                } finally {
                    bytes.release();
                }
            }
        };
        outbound.setContext(context);
    }

    private void feed(byte[] bytes) {
        Buffer buffer = Buffer.buffer(bytes);
        try { inbound.internalInboundHandler.handle(buffer, 1); }
        finally { buffer.release(); }
    }

    @AfterEach void close() {
        outbound.unsafe().closeForcibly();
        inbound.mBuffers.values().forEach(Buffer::release);
        inbound.mBuffers.clear();
        inbound.unsafe().closeForcibly();
        context.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
        context.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
    }

    @Test void tcpAndRemoteEventBusPreservePendingSuccessAndFailureAcrossFraming() {
        for (boolean eventBus : new boolean[] {false, true}) {
            for (AsyncMessageStatus status : AsyncMessageStatus.values()) {
                AbstractInteractMessage message = eventBus ? new EventBusMessage("request") : new TCPMessage();
                message.setSocket(outbound);
                int before = received.size();
                if (status == AsyncMessageStatus.CREATED) {
                    outbound.writeAndFlush(message.serialize().toComBuff());
                } else if (status == AsyncMessageStatus.SUCCEEDED) {
                    message.replyAndTerminate(status, Buffer.buffer("response"), null);
                } else {
                    message.replyAndTerminate(status, null, new IllegalStateException("remote failure"));
                }
                assertEquals(before + 1, received.size());
                AbstractInteractMessage reply = received.getLast();
                assertEquals(message.getId(), reply.getId());
                assertEquals(status, reply.getStatus());
                assertEquals(status == AsyncMessageStatus.SUCCEEDED, reply.succeeded());
                assertEquals(status == AsyncMessageStatus.FAILED, reply.failed());
                assertEquals(reply.failed(), reply.isFailed());
                assertEquals(reply.failed(), reply.cause() != null);
                if (reply.failed()) assertEquals("remote failure", reply.cause().getMessage());
                if (reply.succeeded()) assertEquals("response", reply.getPayload().toString());
                if (status != AsyncMessageStatus.CREATED) {
                    assertThrows(InteracMessageException.class, () -> message.replyFail("late"));
                    assertEquals(before + 1, received.size());
                }
            }
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    @Test void cacheOperationFailuresReachTheWireAsFailuresWithTheOriginalCause() {
        Throwable error = new IllegalStateException("cache failure");
        cacheHandler = (CacheMessageHandler) Proxy.newProxyInstance(
                CacheMessageHandler.class.getClassLoader(), new Class<?>[] {CacheMessageHandler.class},
                (proxy, method, arguments) -> {
                    ((Handler) arguments[arguments.length - 1]).handle(Future.failedFuture(error));
                    return null;
                });
        CommunicationSpi spi = new CommunicationSpi(context, null, new CommunicationSpiConfig()) {
            @Override public Context getContext() { return context; }
        };
        int[] requests = {
            TcpMessageCode.TCP_COM_CACHE_SYNC_REQUEST, TcpMessageCode.TCP_COM_CACHE_CREATE,
            TcpMessageCode.TCP_COM_CACHE_QUERY, TcpMessageCode.TCP_COM_CACHE_PUT,
            TcpMessageCode.TCP_COM_CACHE_REMOVE, TcpMessageCode.TCP_COM_CACHE_DISPOSE,
            TcpMessageCode.TCP_COM_CACHE_SET_PNID
        };
        for (int code : requests) {
            CacheMessage<Object> request = new CacheMessage<>();
            request.setCode(code).setSocket(outbound).setPayload(Buffer.buffer("{}"));
            int before = received.size();
            spi.getMessageReceiveHandler().handle(request);
            assertEquals(before + 1, received.size());
            AbstractInteractMessage response = received.getLast();
            assertTrue(response.failed(), "Failure status lost for request code " + code);
            assertFalse(response.succeeded());
            assertEquals("cache failure", response.cause().getMessage());
            assertEquals(request.getId(), response.getId());
            assertEquals(code == TcpMessageCode.TCP_COM_CACHE_SYNC_REQUEST
                    ? TcpMessageCode.TCP_COM_CACHE_SYNC_RESPONSE : TcpMessageCode.TCP_COM_CACHE_OPS_FAIL,
                    response.getCode());
        }
    }

    @Test void tcpSendFailureAndEventBusConversionKeepTheFailureState() {
        CommunicationSpi spi = new CommunicationSpi(context, null, new CommunicationSpiConfig());
        AtomicReference<AbstractInteractMessage> response = new AtomicReference<>();
        spi.send(null, new TCPMessage(), 100, response::set);
        assertNotNull(response.get());
        assertTrue(response.get().failed());
        assertNotNull(response.get().cause());
        EventBusMessage eventBus = new EventBusMessage((TCPMessage) response.get());
        assertTrue(eventBus.failed());
        assertFalse(eventBus.succeeded());
        assertSame(response.get().cause(), eventBus.cause());
    }
}
