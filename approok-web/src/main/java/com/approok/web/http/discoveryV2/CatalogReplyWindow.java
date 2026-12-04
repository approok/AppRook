package com.approok.web.http.discoveryV2;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.util.ReferenceCountUtil;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Supplier;

/** Limits catalog frames from admission through completion of the socket write. */
final class CatalogReplyWindow {
    private final Map<Channel, Slot> writes = new HashMap<>();

    /** Reserves one of four node-wide slots. Each writable connection can hold one. */
    synchronized Slot reserve(Channel socket) {
        if (!socket.isActive() || !socket.isWritable() || writes.size() >= 4 || writes.containsKey(socket)) return null;
        var slot = new Slot(socket);
        writes.put(socket, slot);
        socket.closeFuture().addListener(slot);
        return slot;
    }

    /**
     * Tracks an in-flight catalog reply within the bounded response window.
     */
    final class Slot implements ChannelFutureListener {
        private final Channel socket;

        private Slot(Channel socket) { this.socket = socket; }

        /** Hands the prepared frame to Netty or releases it if the connection can no longer accept it. */
        void send(ByteBuf frame, Supplier<ChannelFuture> write) {
            try {
                socket.eventLoop().execute(() -> {
                    if (!socket.isActive() || !socket.isWritable()) { discard(frame); return; }
                    ChannelFuture sent;
                    try { sent = write.get(); }
                    catch (RuntimeException rejected) { discard(frame); return; }
                    sent.addListener(this);
                });
            } catch (RejectedExecutionException stopped) { discard(frame); }
        }

        private void discard(ByteBuf frame) {
            ReferenceCountUtil.release(frame);
            release();
        }

        @Override public void operationComplete(ChannelFuture ignored) { release(); }

        private void release() {
            synchronized (CatalogReplyWindow.this) {
                if (writes.remove(socket, this)) socket.closeFuture().removeListener(this);
            }
        }
    }
}
