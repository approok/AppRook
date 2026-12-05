package com.approok.core.eventbus;

import com.approok.core.Context;
import com.approok.core.app.AppRookConfig;
import com.approok.core.buffer.Buffer;
import com.approok.core.message.InteracMessageException;
import com.approok.core.type.AsyncMessageStatus;
import com.approok.core.type.TcpMessageCode;
import org.junit.jupiter.api.Test;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import static org.junit.jupiter.api.Assertions.*;

class EventBusMessageStateTest {
    private static EventBusMessage local() {
        EventBusMessage message = new EventBusMessage("request").setTopic("test");
        message.setLocal(true);
        return message;
    }

    @Test void localRequestRemainsPendingUntilConsumerRepliesSuccessfully() {
        var config = AppRookConfig.defaultConfig();
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        var context = new Context(config) {};
        EventBus bus = new EventBus(context, new EventBusConfig()) {{ initialized = true; }};
        try {
            AtomicReference<EventBusMessage> received = new AtomicReference<>();
            bus.getLocalConsumers().put(com.approok.core.eventbus.Consumer.create("consumer", "test", "local"), received::set);
            EventBusMessage request = new EventBusMessage("request").setTopic("test");
            AtomicInteger replies = new AtomicInteger();
            bus.request(request, false, true, response -> {
                assertTrue(response.succeeded());
                assertFalse(response.failed());
                assertFalse(response.isFailed());
                assertNull(response.cause());
                assertEquals("response", response.getPayload().toString());
                assertEquals(request.getId(), response.getId());
                replies.incrementAndGet();
            });
            assertSame(request, received.get());
            assertFalse(request.succeeded());
            assertFalse(request.failed());
            assertNull(request.cause());
            assertEquals(0, replies.get());
            received.get().replySuccess(Buffer.buffer("response"));
            assertEquals(1, replies.get());
            assertTrue(request.isTerminated());
            assertThrows(InteracMessageException.class, () -> request.replyFail("late"));
        } finally {
            bus.close();
            context.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
            context.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
        }
    }

    @Test void everyLocalFailureReplyOverloadPublishesFailureBeforeCallback() {
        Throwable error = new IllegalArgumentException("reply failure");
        java.util.List<Consumer<EventBusMessage>> replies = java.util.List.of(
                message -> message.replyFail(error),
                message -> message.replyFail("reply failure"),
                message -> message.reply(AsyncMessageStatus.FAILED, null, error),
                message -> message.replyAndTerminate(AsyncMessageStatus.FAILED, null, error),
                message -> message.reply(AsyncMessageStatus.FAILED, null, error, false));
        for (Consumer<EventBusMessage> reply : replies) {
            EventBusMessage message = local();
            AtomicInteger calls = new AtomicInteger();
            message.localHandler = response -> {
                assertFalse(response.succeeded());
                assertTrue(response.failed());
                assertTrue(response.isFailed());
                assertEquals("reply failure", response.cause().getMessage());
                assertEquals(TcpMessageCode.TCP_COM_EVENT_BUS_REQUEST_FAIL, response.getCode());
                assertEquals(message.getId(), response.getId());
                assertEquals("test", response.getTopic());
                calls.incrementAndGet();
            };
            reply.accept(message);
            assertEquals(1, calls.get());
        }
    }

    @Test void explicitSuccessClearsAnEarlierNonTerminatingFailure() {
        EventBusMessage message = local();
        AtomicInteger calls = new AtomicInteger();
        message.localHandler = response -> {
            if (calls.getAndIncrement() == 0) {
                assertTrue(response.failed());
                assertNotNull(response.cause());
            } else {
                assertTrue(response.succeeded());
                assertFalse(response.failed());
                assertNull(response.cause());
            }
        };
        message.reply(AsyncMessageStatus.FAILED, null, new Exception("first"), false);
        message.replySuccess((Buffer) null);
        assertEquals(2, calls.get());
    }

    @Test void causeCannotBeHiddenByASuccessReplyStatus() {
        EventBusMessage message = local();
        Throwable error = new Exception("conflicting outcome");
        message.localHandler = response -> {
            assertFalse(response.succeeded());
            assertTrue(response.failed());
            assertSame(error, response.cause());
        };
        message.reply(AsyncMessageStatus.SUCCEEDED, null, error);
        assertTrue(message.failed());
    }
}
