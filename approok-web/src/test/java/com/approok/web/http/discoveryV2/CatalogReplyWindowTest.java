package com.approok.web.http.discoveryV2;

import static org.junit.jupiter.api.Assertions.*;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.ArrayList;
import java.util.concurrent.RejectedExecutionException;
import org.junit.jupiter.api.Test;

class CatalogReplyWindowTest {
    /** Retains catalog writes until the test acknowledges them. Other messages pass through. */
    private static final class DelayedWrite extends ChannelOutboundHandlerAdapter {
        ByteBuf frame;
        ChannelPromise pending;

        @Override public void write(ChannelHandlerContext ctx, Object message, ChannelPromise promise) {
            if (message instanceof ByteBuf bytes) {
                assertNull(frame);
                frame = bytes;
                pending = promise;
            } else ctx.write(message,promise);
        }

        void acknowledge() {
            if (frame == null) return;
            frame.release();
            frame = null;
            pending.trySuccess();
        }
    }

    @Test void fourPendingFramesBoundTheNodeUntilWriteCompletionOrDisconnect() {
        var window = new CatalogReplyWindow();
        var sockets = new ArrayList<EmbeddedChannel>();
        var writes = new ArrayList<DelayedWrite>();
        try {
            for (int i = 0; i < 5; i++) {
                var delay = new DelayedWrite();
                writes.add(delay);
                sockets.add(new EmbeddedChannel(delay));
            }
            for (int i = 0; i < 4; i++) {
                var socket = sockets.get(i);
                var frame = socket.alloc().directBuffer(1024).writeZero(1024);
                var slot = window.reserve(socket);
                assertNotNull(slot);
                slot.send(frame, () -> socket.writeAndFlush(frame));
                socket.runPendingTasks();
                assertSame(frame,writes.get(i).frame);
                assertFalse(writes.get(i).pending.isDone());
                assertNull(window.reserve(socket));
            }
            assertNull(window.reserve(sockets.get(4)));
            assertTrue(sockets.getFirst().writeOutbound("normal TCP traffic"));
            assertEquals("normal TCP traffic",sockets.getFirst().readOutbound());
            sockets.getFirst().close();
            sockets.getFirst().runPendingTasks();
            // Connection close must free a slot even if the write promise hasn't been completed yet.
            assertNotNull(window.reserve(sockets.get(4)));
            writes.getFirst().acknowledge();
            sockets.getFirst().runPendingTasks();
            assertNull(window.reserve(sockets.get(4)));
            writes.get(1).acknowledge();
            sockets.get(1).runPendingTasks();
            assertNotNull(window.reserve(sockets.get(1)));
        } finally {
            writes.forEach(DelayedWrite::acknowledge);
            sockets.forEach(EmbeddedChannel::finishAndReleaseAll);
        }
    }

    @Test void unwritableOrRejectedSocketDiscardsFrameAndReturnsSlot() {
        var window = new CatalogReplyWindow();
        var socket = new EmbeddedChannel();
        try {
            var slot = window.reserve(socket);
            assertNotNull(slot);
            socket.unsafe().outboundBuffer().setUserDefinedWritability(1,false);
            var frame = socket.alloc().directBuffer(3).writeZero(3);
            slot.send(frame, () -> fail("unwritable socket accepted another frame"));
            socket.runPendingTasks();
            assertEquals(0, frame.refCnt());
            assertNull(window.reserve(socket));
            socket.unsafe().outboundBuffer().setUserDefinedWritability(1,true);
            slot = window.reserve(socket);
            assertNotNull(slot);
            var rejected = socket.alloc().directBuffer(3).writeZero(3);
            slot.send(rejected, () -> { throw new RejectedExecutionException("stopping"); });
            socket.runPendingTasks();
            assertEquals(0,rejected.refCnt());
            assertNotNull(window.reserve(socket));
        } finally { socket.finishAndReleaseAll(); }
    }
}
