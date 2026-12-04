package com.approok.cache;

import com.approok.cache.query.expr.CacheQuery;
import com.approok.core.async.Future;
import com.approok.core.buffer.Buffer;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.socket.tcp.TCPMessageSocket;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelFuture;
import io.netty.channel.DefaultChannelPromise;
import io.netty.util.concurrent.ImmediateEventExecutor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class CacheReplicationTransportTest {
    @TempDir Path directory;
    static class Decoder extends TCPMessageSocket {
        void feed(Buffer frame) { internalInboundHandler.handle(frame, 1); }
        public void release() { mBuffers.values().forEach(Buffer::release); mBuffers.clear(); unsafe().closeForcibly(); }
    }

    @Test void realMessageHandlerFramingAndReplyPreserveReplicationAckForPutAndRemove() {
        transport(false);
    }
    @Test void durableReceiptSurvivesProductionFramingForPutAndRemove() { transport(true); }

    private void transport(boolean durable) {
        try (ReplicationFixture source = new ReplicationFixture("primary", 64, durable ? directory.resolve("sender") : null);
             ReplicationFixture replica = new ReplicationFixture("replica", 64, durable ? directory.resolve("receiver") : null)) {
            List<AbstractInteractMessage> replies = new ArrayList<>();
            Decoder decoder = new Decoder(); decoder.handler(replies::add);
            TCPMessageSocket outbound = new TCPMessageSocket() {
                @Override public boolean isActive() { return true; }
                @Override public ChannelFuture writeAndFlush(Object frame) {
                    ByteBuf bytes = (ByteBuf) frame;
                    Buffer input = Buffer.buffer(new byte[bytes.readableBytes()]);
                    try {
                        byte[] copy = new byte[bytes.readableBytes()]; bytes.getBytes(bytes.readerIndex(), copy);
                        input.release(); input = Buffer.buffer(copy); decoder.feed(input);
                        return new DefaultChannelPromise(this, ImmediateEventExecutor.INSTANCE).setSuccess();
                    } finally { input.release(); bytes.release(); }
                }
            };
            outbound.setContext(replica.context);
            try {
                replica.node("primary", false).setComSocket(outbound);
                source.node("replica", true).setCacheReplicationIdentity(replica.context.getCacheReplicationIdentity());
                Future<Object> put = source.cache.put("key", "value"); source.run();
                var first = source.sent.getFirst(); first.message().setSocket(outbound);
                replica.cluster.getCommunicationSpi().getMessageReceiveHandler().handle(first.message());
                assertEquals(1, replies.size()); assertTrue(replies.getFirst().succeeded());
                first.reply().handle(replies.getFirst()); source.run();
                assertTrue(put.succeeded()); assertTrue(source.cache.getRemoteQueue().isEmpty());
                assertEquals("value", replica.cache.get("key"));

                Future<List<Object>> remove = source.cache.remove(CacheQuery.all()); source.run();
                var second = source.sent.get(1); second.message().setSocket(outbound);
                replica.cluster.getCommunicationSpi().getMessageReceiveHandler().handle(second.message());
                assertEquals(2, replies.size()); assertTrue(replies.get(1).succeeded());
                second.reply().handle(replies.get(1)); source.run();
                assertTrue(remove.succeeded()); assertEquals(List.of("key"), remove.result());
                assertTrue(source.cache.getRemoteQueue().isEmpty()); assertTrue(replica.cache.store().isEmpty());
            } finally { outbound.unsafe().closeForcibly(); decoder.release(); }
        }
    }
}
