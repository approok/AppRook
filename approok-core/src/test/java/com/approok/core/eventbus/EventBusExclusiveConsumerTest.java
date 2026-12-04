package com.approok.core.eventbus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.Handler;
import com.approok.core.cluster.Cluster;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.socket.spi.CommunicationSpi;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.type.TcpMessageCode;
import org.junit.jupiter.api.Test;

class EventBusExclusiveConsumerTest {

    @Test
    void withdrawalFollowsAnInProgressClusterAnnouncement() throws Exception {
        var settings = AppRookConfig.defaultConfig();
        settings.setContextThreadCount(1);
        settings.setWorkerThreadCount(1);
        var context = new EventBusApplication("exclusive-event-bus-test", settings);
        context.setId("local");
        context.setAttributes(Map.of());
        var peer = new ClusterNode();
        peer.setId("remote");
        var cluster = new Cluster();
        cluster.setContext(context);
        cluster.setNodes(Map.of(peer.id(), peer));
        context.cluster(cluster);

        var announcing = new CountDownLatch(1);
        var releaseAnnouncement = new CountDownLatch(1);
        var sent = new CopyOnWriteArrayList<Integer>();
        cluster.setCommunicationSpi(new CommunicationSpi(context, cluster, new CommunicationSpiConfig()) {
            @Override
            public void send(ClusterNode node, AbstractInteractMessage message, Handler<AbstractInteractMessage> handler) {
                if (message.getCode() == TcpMessageCode.TCP_COM_EVENT_BUS_CONSUMER_REGISTRED) {
                    announcing.countDown();
                    try {
                        if (!releaseAnnouncement.await(5, TimeUnit.SECONDS)) {
                            throw new AssertionError("Timed out waiting for the removal to contend with the announcement");
                        }
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(interrupted);
                    }
                }
                sent.add(message.getCode());
            }
        });

        var bus = new EventBus(cluster, new EventBusConfig());
        String topic = "billing.invoice.submit";
        var opening = new FutureTask<>(() -> bus.consumerExclusive(topic, message -> {}));
        var removing = new FutureTask<>(() -> bus.removeConsumer(topic), null);
        Thread.ofPlatform().daemon().start(opening);
        try {
            assertTrue(announcing.await(5, TimeUnit.SECONDS));
            Thread remover = Thread.ofPlatform().daemon().start(removing);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (remover.getState() != Thread.State.BLOCKED && !removing.isDone() && System.nanoTime() < deadline) {
                Thread.sleep(1);
            }
            assertEquals(Thread.State.BLOCKED, remover.getState(),
                    "Removal must wait until the outbound registration is queued");
            releaseAnnouncement.countDown();
            removing.get(5, TimeUnit.SECONDS);
            opening.get(5, TimeUnit.SECONDS).close();

            assertEquals(List.of(TcpMessageCode.TCP_COM_EVENT_BUS_CONSUMER_REGISTRED,
                    TcpMessageCode.TCP_COM_EVENT_BUS_UNREGISTER_CONSUMER), sent);
            assertFalse(bus.getLocalConsumers().containTopic(topic));
        } finally {
            releaseAnnouncement.countDown();
            context.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
            context.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
        }
    }
}
