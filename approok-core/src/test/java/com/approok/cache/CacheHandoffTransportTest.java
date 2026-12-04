package com.approok.cache;

import com.approok.core.buffer.Buffer;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.socket.spi.CommunicationSpi;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.core.type.TcpMessageCode;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelFuture;
import io.netty.channel.DefaultChannelPromise;
import io.netty.util.concurrent.ImmediateEventExecutor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class CacheHandoffTransportTest {
    @TempDir Path root;
    static final class Link extends TCPMessageSocket {
        final Deque<Runnable> network;
        Link peer;
        final List<AbstractInteractMessage> received = new ArrayList<>();
        Link(ReplicationFixture fixture, Deque<Runnable> network) {
            this.network = network; setContext(fixture.context);
            handler(message -> { received.add(message); fixture.cluster.getCommunicationSpi().getMessageReceiveHandler().handle(message); });
        }
        @Override public boolean isActive() { return isOpen(); }
        @Override public ChannelFuture writeAndFlush(Object frame) {
            ByteBuf bytes = (ByteBuf) frame;
            try {
                if (!isOpen()) return new DefaultChannelPromise(this, ImmediateEventExecutor.INSTANCE)
                        .setFailure(new java.nio.channels.ClosedChannelException());
                byte[] payload = new byte[bytes.readableBytes()]; bytes.getBytes(bytes.readerIndex(), payload);
                network.add(() -> {
                    Buffer input = Buffer.buffer(payload);
                    try { peer.internalInboundHandler.handle(input, 1); } finally { input.release(); }
                });
                return new DefaultChannelPromise(this, ImmediateEventExecutor.INSTANCE).setSuccess();
            } finally { bytes.release(); }
        }
        void release() {
            if (isRegistered()) close().syncUninterruptibly(); else unsafe().closeForcibly();
            mBuffers.values().forEach(Buffer::release); mBuffers.clear();
        }
    }
    private void drain(Deque<Runnable> network, ReplicationFixture... nodes) {
        for (int step = 0; step < 1000; step++) {
            for (var node : nodes) node.run();
            if (network.isEmpty()) return; network.removeFirst().run();
        }
        fail("TCP handoff did not quiesce");
    }

    @Test void actualSpiRequestMatchingFramingAndAuthenticatedHandlersPerformHandoff() {
        try (var old = new ReplicationFixture("primary", 64, root.resolve("old"));
             var next = new ReplicationFixture("backup", 64, root.resolve("new"))) {
            Deque<Runnable> network = new ArrayDeque<>();
            old.cluster.setCommunicationSpi(new CommunicationSpi(old.context, old.cluster, new CommunicationSpiConfig()));
            next.cluster.setCommunicationSpi(new CommunicationSpi(next.context, next.cluster, new CommunicationSpiConfig()));
            var atOld = new Link(old, network); var atNext = new Link(next, network);
            try {
                atOld.peer = atNext; atNext.peer = atOld;
                var backup = old.node("backup", false); backup.setComSocket(atOld); backup.setCacheReplicationIdentity(next.context.getCacheReplicationIdentity());
                var primary = next.node("primary", false); primary.setComSocket(atNext); primary.setCacheReplicationIdentity(old.context.getCacheReplicationIdentity());
                next.cache.setPrimaryNodeId("primary");
                old.node("replica", false).setCacheReplicationIdentity(UUID.randomUUID().toString());
                old.cache.put("k", "value"); drain(network, old, next);
                assertEquals("value", next.cache.store().get("k")); assertEquals(1, old.cache.getRemoteQueue().size());
                next.cache.setPrimaryNodeId("backup"); old.cache.primaryHandoff.accept(next.cache.primaryHandoff.announcement());
                drain(network, old, next);
                assertTrue(old.cache.getRemoteQueue().isEmpty()); assertEquals(1, next.cache.getRemoteQueue().size());
                assertTrue(next.cache.primaryHandoff.state.ready); assertTrue(next.cache.primaryHandoff.state.cleanup.isEmpty());
                assertEquals(2, atNext.received.stream().filter(message -> message.getCode() == TcpMessageCode.TCP_COM_CACHE_HANDOFF_REPLY).count(),
                        "Both fetch and retirement must cross the framed TCP handler");
            } finally { atOld.release(); atNext.release(); }
        }
    }

    @Test void obsoleteSocketCannotRetireOutboxEvenWithAValidPrimaryIdAndExportId() {
        try (var old = new ReplicationFixture("primary", 64, root.resolve("old"));
             var next = new ReplicationFixture("backup", 64, root.resolve("new"))) {
            old.node("replica", false).setCacheReplicationIdentity(UUID.randomUUID().toString());
            assertTrue(old.cache.put("k", "pending").succeeded());
            var backup = old.node("backup", true); backup.setCacheReplicationIdentity(next.context.getCacheReplicationIdentity());
            next.node("primary", true).setCacheReplicationIdentity(old.context.getCacheReplicationIdentity());
            next.cache.setPrimaryNodeId("backup"); old.cache.primaryHandoff.accept(next.cache.primaryHandoff.announcement());
            Deque<Runnable> network = new ArrayDeque<>(); var stale = new Link(old, network); var receive = new Link(next, network);
            stale.peer = receive; receive.peer = stale;
            try {
                var source = old.cache.primaryHandoff.state.activeExport;
                CacheMessage<Object> message = new CacheMessage<>(); message.setCacheName("data"); message.setNodeId("backup");
                message.setCode(TcpMessageCode.TCP_COM_CACHE_HANDOFF); message.setSocket(stale);
                message.setValue(new CachePrimaryHandoff.Request(source, old.cache.primaryHandoff.state.exports.get(source), next.cache.primaryHandoff.announcement()));
                old.cluster.getCommunicationSpi().getMessageReceiveHandler().handle(message);
                while (!network.isEmpty()) network.removeFirst().run();
                assertEquals(1, old.cache.getRemoteQueue().size()); assertFalse(old.cache.primaryHandoff.state.exportRetired);
                assertTrue(receive.received.getFirst().failed());
                CacheMessage<Object> put = CacheMessage.from(old.cache, "k", "invalid"); put.setNodeId("backup");
                put.setPrimaryNodeId("backup"); put.setPrimaryTerm(next.cache.getPrimaryTerm());
                put.setPrimaryIdentity(next.context.getCacheReplicationIdentity()); put.setReplicationStream("stale-connection");
                put.setReplicationSequence(1); put.setDurableReplication(true); put.setSocket(stale); put.setCode(TcpMessageCode.TCP_COM_CACHE_PUT);
                old.cluster.getCommunicationSpi().getMessageReceiveHandler().handle(put);
                while (!network.isEmpty()) network.removeFirst().run();
                assertEquals("pending", old.cache.store().get("k")); assertTrue(receive.received.get(1).failed());
            } finally { stale.release(); receive.release(); }
        }
    }
}
