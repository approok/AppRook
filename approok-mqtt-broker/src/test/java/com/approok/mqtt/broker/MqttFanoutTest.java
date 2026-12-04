package com.approok.mqtt.broker;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import com.approok.core.app.AppRookConfig;
import com.approok.core.json.JsonObject;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.group.ChannelGroup;
import io.netty.handler.codec.mqtt.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class MqttFanoutTest {
    @Test void memoryFanoutReturnsToTcpReadsBeforeFinishingAllSlices() throws Exception {
        var broker = MqttBrokerTest.application(MqttBrokerConfig.of(new JsonObject("{\"listeners\":[{\"port\":0}]}")));
        var loop = broker.getContextEventLoopGroup().next();
        var fanout = new MqttFanout(loop, MqttBrokerConfig.defaults().limits());
        int recipients = 3200;
        var delivered = new AtomicInteger();
        var observed = new CompletableFuture<Integer>();
        var complete = new CompletableFuture<Boolean>();
        try {
            MqttBrokerTest.deploy(broker);
            try (var observer = new MqttQos1ResumeTest.Peer(broker.listenerAddresses().getFirst().getPort())) {
                observer.connect("ping-during-fanout", true, false);
                var serverField = MqttBrokerApplication.class.getDeclaredField("server");
                serverField.setAccessible(true);
                var groupField = MqttBrokerServer.class.getDeclaredField("connections");
                groupField.setAccessible(true);
                var channels = (ChannelGroup) groupField.get(serverField.get(broker));
                var channel = channels.iterator().next();
                var subscribers = Collections.<MqttFanout.Subscriber>nCopies(recipients, ignored -> {
                    if (delivered.incrementAndGet() == 1) {
                        try {
                            observer.send(0xc0, new byte[0]);
                        } catch (IOException failure) {
                            observed.completeExceptionally(failure);
                        }
                    }
                    return true;
                });
                loop.submit(() -> {
                    channel.pipeline().addBefore("mqtt", "observe-ping", new ChannelInboundHandlerAdapter() {
                        @Override public void channelRead(ChannelHandlerContext ctx, Object message) {
                            if (message instanceof MqttMessage mqtt && mqtt.fixedHeader().messageType() == MqttMessageType.PINGREQ)
                                observed.complete(delivered.get());
                            ctx.fireChannelRead(message);
                        }
                    });
                    var message = publication(1, 8);
                    try {
                        fanout.offer(message, 8, subscribers, complete::complete);
                    } finally {
                        message.release();
                    }
                }).sync();
                observer.expectHeader(0xd0, 0);
                int inProgress = observed.get(5, SECONDS);
                assertTrue(inProgress > 0 && inProgress < recipients, "TCP read must run before the final fan-out slice");
                assertTrue(complete.get(5, SECONDS));
                assertEquals(recipients, delivered.get());
            }
        } finally {
            loop.submit(fanout::close).sync();
            MqttBrokerTest.stop(broker);
        }
    }

    @Test void materializesOneIndependentPayloadForAllRecipients() {
        var channel = new io.netty.channel.embedded.EmbeddedChannel();
        var fanout = new MqttFanout(channel.eventLoop(), new MqttBrokerConfig.Limits(10, 32, 4));
        var message = publication(21, 8);
        var firstPayload = new AtomicReference<byte[]>();
        try {
            fanout.offer(message, 8, List.<MqttFanout.Subscriber>of(publication -> {
                firstPayload.set(publication.payload());
                assertArrayEquals(new byte[]{21, 0, 0}, firstPayload.get());
                message.payload().setByte(0, 42);
                return true;
            }, publication -> {
                assertSame(firstPayload.get(), publication.payload());
                assertEquals(21, publication.payload()[0]);
                return true;
            }));
            channel.runPendingTasks();
            assertNotNull(firstPayload.get());
            assertEquals(1, message.refCnt());
        } finally {
            fanout.close();
            message.release();
            channel.finishAndReleaseAll();
        }
    }

    @ParameterizedTest @CsvSource({"8,32", "2048,2"})
    void contextProgressesBetweenSlicesAndDeliveryRetainsFifo(int wireBytes, int firstSlice) throws Exception {
        var runtime = AppRookConfig.defaultConfig();
        runtime.setContextThreadCount(1);
        runtime.setWorkerThreadCount(1);
        var app = new MqttBrokerApplication("fanout-test", runtime);
        var loop = app.getContextEventLoopGroup().next();
        var fanout = new MqttFanout(loop, new MqttBrokerConfig.Limits(100, 4096, 10, 2, 1000000L));
        var delivered = new AtomicInteger();
        var wrongOrder = new AtomicInteger();
        var finished = new CountDownLatch(200);
        var between = new CompletableFuture<Integer>();
        var first = publication(1, wireBytes);
        var second = publication(2, wireBytes);
        var third = publication(3, wireBytes);
        try {
            List<MqttFanout.Subscriber> clients = Collections.nCopies(100, message -> {
                int expected = delivered.getAndIncrement() < 100 ? 1 : 2;
                if (message.message.payload().getByte(0) != expected) wrongOrder.incrementAndGet();
                finished.countDown();
                return true;
            });
            loop.submit(() -> {
                fanout.offer(first, wireBytes, clients);
                fanout.offer(second, wireBytes, clients);
                fanout.offer(third, wireBytes, clients);
                assertEquals(1, fanout.droppedPublications());
                assertEquals(1, third.refCnt()); // rejected before retaining
                first.release();
                second.release();
                third.release();
                app.runOnContext(unused -> between.complete(delivered.get()));
            }).sync();
            assertEquals(firstSlice, between.get(5, SECONDS));
            assertTrue(finished.await(5, SECONDS));
            loop.submit(() -> {
                assertEquals(0, wrongOrder.get());
                assertEquals(0, first.refCnt());
                assertEquals(0, second.refCnt());
            }).sync();
        } finally {
            loop.submit(fanout::close).sync();
            var stopped = new CompletableFuture<Void>();
            app.stopApplication(outcome -> stopped.complete(null));
            stopped.get(5, SECONDS);
        }
    }

    @Test void chargesAllRecipientsBeforeAdmissionAndReleasesQueuedPayloadOnShutdown() throws Exception {
        var channel = new io.netty.channel.embedded.EmbeddedChannel();
        var fanout = new MqttFanout(channel.eventLoop(), new MqttBrokerConfig.Limits(10, 32, 4, 10, 31L));
        var accepted = publication(1, 8);
        var rejected = publication(2, 8);
        var clients = Collections.<MqttFanout.Subscriber>nCopies(2, ignored -> fail("Closed queue delivered a message"));
        fanout.offer(accepted, 8, clients); // 16 bytes of work
        fanout.offer(rejected, 8, clients); // 32 would exceed the 31-byte limit
        assertEquals(1, fanout.droppedPublications());
        assertEquals(2, accepted.refCnt());
        assertEquals(1, rejected.refCnt());
        accepted.release();
        rejected.release();
        fanout.close();
        channel.runPendingTasks();
        channel.finishAndReleaseAll();
        assertEquals(0, accepted.refCnt());
        assertEquals(0, rejected.refCnt());
    }

    private static MqttPublishMessage publication(int id, int wireBytes) {
        var data = Unpooled.buffer(wireBytes - 5).writeByte(id).writeZero(wireBytes - 6);
        return new MqttPublishMessage(new MqttFixedHeader(MqttMessageType.PUBLISH, false,
                MqttQoS.AT_MOST_ONCE, false, wireBytes - 2), new MqttPublishVariableHeader("t", -1), data);
    }
}
